
package com.womomo8.livesub.translation;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.StampedLock;

/**
 * Manages the local VoxNexus GGUF translation model.
 *
 * This class imports and validates the model file.
 * It does not load or initialize the native engine.
 */
public final class VoxNexusModelManager {

    private static final String MODEL_DIRECTORY =
            "models/voxnexus";

    private static final String MODEL_FILE_NAME =
            "VoxNexus-MT-0.6B-Q4_0.gguf";

    private static final String TEMP_FILE_NAME =
            MODEL_FILE_NAME + ".importing";

    private static final String BACKUP_FILE_NAME =
            MODEL_FILE_NAME + ".previous";

    private static final int COPY_BUFFER_SIZE =
            64 * 1024;

    /*
     * Prevent concurrent imports from sharing temporary
     * and backup files.
     */
    private static final Object IMPORT_LOCK = new Object();

    /* Protects the model file from replacement while an engine uses it. */
    private static final StampedLock MODEL_ACCESS_LOCK = new StampedLock();

    private VoxNexusModelManager() {
    }

    /** Acquires a lease that prevents model replacement until released. */
    public static ModelUseLease acquireModelUse() {
        long stamp = MODEL_ACCESS_LOCK.readLock();
        return new ModelUseLease(stamp);
    }

    public static final class ModelUseLease implements AutoCloseable {
        private final long stamp;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private ModelUseLease(long stamp) {
            this.stamp = stamp;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                MODEL_ACCESS_LOCK.unlockRead(stamp);
            }
        }
    }

    /**
     * Returns the fixed internal model path.
     * The returned file may not exist yet.
     */
    public static File getModelFile(Context context)
            throws IOException {

        if (context == null) {
            throw new IllegalArgumentException(
                    "Context cannot be null"
            );
        }

        Context appContext =
                context.getApplicationContext();

        if (appContext == null) {
            throw new IllegalArgumentException(
                    "Application context cannot be null"
            );
        }

        File directory = new File(
                appContext.getFilesDir(),
                MODEL_DIRECTORY
        );

        return new File(
                directory,
                MODEL_FILE_NAME
        ).getCanonicalFile();
    }

    /**
     * Returns true only when the model exists, is readable,
     * and has a valid GGUF magic header.
     *
     * This does not prove that the complete model can load.
     */
    public static boolean hasValidModel(Context context) {

        long stamp = MODEL_ACCESS_LOCK.readLock();
        try {
            return isValidModelFile(getModelFile(context));
        } catch (IOException error) {
            return false;
        } finally {
            MODEL_ACCESS_LOCK.unlockRead(stamp);
        }
    }

    /**
     * Imports a model from an Android content URI.
     *
     * The model-use write lock prevents replacement while a native
     * engine holds a model-use lease.
     *
     * The source URI is read immediately, so persistent
     * URI permission is not required after import.
     *
     * @return the canonical internal model file
     */
    public static File importModel(
            Context context,
            Uri sourceUri) throws IOException {

        if (context == null) {
            throw new IllegalArgumentException(
                    "Context cannot be null"
            );
        }

        if (sourceUri == null) {
            throw new IllegalArgumentException(
                    "Model source URI cannot be null"
            );
        }

        long stamp = MODEL_ACCESS_LOCK.writeLock();
        try {
            synchronized (IMPORT_LOCK) {
                return importModelLocked(
                        context.getApplicationContext(),
                        sourceUri
                );
            }
        } finally {
            MODEL_ACCESS_LOCK.unlockWrite(stamp);
        }
    }

    private static File importModelLocked(
            Context appContext,
            Uri sourceUri) throws IOException {

        if (appContext == null) {
            throw new IllegalArgumentException(
                    "Application context cannot be null"
            );
        }

        File modelFile = getModelFile(appContext);
        File directory = modelFile.getParentFile();

        if (directory == null) {
            throw new IOException(
                    "Invalid model directory"
            );
        }

        if (!directory.exists()
                && !directory.mkdirs()) {
            throw new IOException(
                    "Unable to create model directory: "
                            + directory.getAbsolutePath()
            );
        }

        if (!directory.isDirectory()) {
            throw new IOException(
                    "Model path is not a directory: "
                            + directory.getAbsolutePath()
            );
        }

        File temporaryFile = new File(
                directory,
                TEMP_FILE_NAME
        );

        File backupFile = new File(
                directory,
                BACKUP_FILE_NAME
        );

        deleteFileOrThrow(temporaryFile);

        ContentResolver resolver =
                appContext.getContentResolver();

        try (InputStream input =
                     resolver.openInputStream(sourceUri)) {

            if (input == null) {
                throw new IOException(
                        "Unable to open selected model file"
                );
            }

            copyToTemporaryFile(
                    input,
                    temporaryFile
            );

        } catch (SecurityException error) {
            temporaryFile.delete();

            throw new IOException(
                    "No permission to read the selected model file",
                    error
            );

        } catch (IOException error) {
            temporaryFile.delete();
            throw error;
        }

        if (!isValidModelFile(temporaryFile)) {
            deleteFileOrThrow(temporaryFile);

            throw new IOException(
                    "Invalid GGUF model file: "
                            + "the file is empty or has an invalid header"
            );
        }

        /*
         * A stale backup must not be silently overwritten.
         * If it cannot be removed, abort before moving the
         * currently installed model.
         */
        deleteFileOrThrow(backupFile);

        boolean previousModelMoved = false;

        if (modelFile.exists()) {

            if (!modelFile.renameTo(backupFile)) {
                deleteFileOrThrow(temporaryFile);

                throw new IOException(
                        "Unable to preserve the existing model"
                );
            }

            previousModelMoved = true;
        }

        if (!temporaryFile.renameTo(modelFile)) {

            if (previousModelMoved) {
                restorePreviousModel(
                        modelFile,
                        backupFile
                );
            }

            temporaryFile.delete();

            throw new IOException(
                    "Unable to install the imported model"
            );
        }

        if (!isValidModelFile(modelFile)) {

            if (!modelFile.delete()) {
                throw new IOException(
                        "Imported model failed validation, "
                                + "but the invalid file could not be removed. "
                                + "Previous model is preserved at: "
                                + backupFile.getAbsolutePath()
                );
            }

            if (previousModelMoved) {
                restorePreviousModel(
                        modelFile,
                        backupFile
                );
            }

            throw new IOException(
                    "Imported model failed final validation"
            );
        }

        /*
         * The new model is installed and validated.
         * Failure to remove the old backup does not invalidate
         * the installed model. Keep the backup rather than
         * risking deletion of the working model.
         */
        if (previousModelMoved) {
            backupFile.delete();
        }

        return modelFile.getCanonicalFile();
    }

    /**
     * Restores the previous model.
     *
     * If restoration fails, the backup is deliberately
     * retained and its path is included in the exception.
     */
    private static void restorePreviousModel(
            File modelFile,
            File backupFile) throws IOException {

        if (!backupFile.exists()) {
            throw new IOException(
                    "Previous model backup is missing: "
                            + backupFile.getAbsolutePath()
            );
        }

        if (modelFile.exists() && !modelFile.delete()) {
            throw new IOException(
                    "Unable to remove the failed replacement. "
                            + "Previous model is preserved at: "
                            + backupFile.getAbsolutePath()
            );
        }

        if (!backupFile.renameTo(modelFile)) {
            throw new IOException(
                    "Unable to restore the previous model. "
                            + "The backup is preserved at: "
                            + backupFile.getAbsolutePath()
            );
        }

        if (!isValidModelFile(modelFile)) {
            throw new IOException(
                    "Restored model failed GGUF header validation: "
                            + modelFile.getAbsolutePath()
            );
        }
    }

    /**
     * Copies the source stream using a bounded memory buffer.
     */
    private static void copyToTemporaryFile(
            InputStream input,
            File temporaryFile) throws IOException {

        byte[] buffer = new byte[COPY_BUFFER_SIZE];

        try (FileOutputStream output =
                     new FileOutputStream(temporaryFile, false)) {

            int count;

            while ((count = input.read(buffer)) != -1) {

                if (count == 0) {
                    continue;
                }

                output.write(buffer, 0, count);
            }

            output.flush();
            output.getFD().sync();
        }
    }

    /**
     * Validates the four-byte GGUF magic header.
     *
     * This does not validate the complete model structure
     * or guarantee that the native engine can load it.
     */
    private static boolean isValidModelFile(
            File file) {

        if (file == null
                || !file.isFile()
                || !file.canRead()
                || file.length() < 4L) {
            return false;
        }

        byte[] header = new byte[4];

        try (FileInputStream input =
                     new FileInputStream(file)) {

            int offset = 0;

            while (offset < header.length) {

                int count = input.read(
                        header,
                        offset,
                        header.length - offset
                );

                if (count < 0) {
                    return false;
                }

                if (count == 0) {
                    continue;
                }

                offset += count;
            }

            return header[0] == 'G'
                    && header[1] == 'G'
                    && header[2] == 'U'
                    && header[3] == 'F';

        } catch (IOException error) {
            return false;
        }
    }

    private static void deleteFileOrThrow(
            File file) throws IOException {

        if (file != null
                && file.exists()
                && !file.delete()) {
            throw new IOException(
                    "Unable to delete file: "
                            + file.getAbsolutePath()
            );
        }
    }
}
