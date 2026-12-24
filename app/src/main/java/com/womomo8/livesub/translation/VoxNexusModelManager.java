
package com.womomo8.livesub.translation;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Manages the local VoxNexus GGUF translation model.
 *
 * Responsibilities:
 * 1. Import a model selected through Android's document picker.
 * 2. Store the model in the application's private files directory.
 * 3. Validate the GGUF file header before accepting the import.
 * 4. Replace an existing model without deleting it before the
 *    replacement has been copied and validated.
 *
 * This class does not load or initialize the native engine.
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

    private VoxNexusModelManager() {
    }

    /**
     * Returns the fixed internal model path.
     *
     * The returned file may not exist yet.
     */
    public static File getModelFile(Context context)
            throws IOException {

        if (context == null) {
            throw new IllegalArgumentException(
                    "Context cannot be null"
            );
        }

        File directory = new File(
                context.getApplicationContext().getFilesDir(),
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
     */
    public static boolean hasValidModel(Context context) {

        try {
            return isValidModelFile(
                    getModelFile(context)
            );
        } catch (IOException error) {
            return false;
        }
    }

    /**
     * Imports a model from an Android content URI.
     *
     * The caller must ensure that no native translation engine
     * is currently using the existing model file.
     *
     * The source URI is read immediately. A persistent URI
     * permission is therefore not required after import.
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

        Context appContext =
                context.getApplicationContext();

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

        File temporaryFile = new File(
                directory,
                TEMP_FILE_NAME
        );

        File backupFile = new File(
                directory,
                BACKUP_FILE_NAME
        );

        deleteTemporaryFile(temporaryFile);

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
            deleteTemporaryFile(temporaryFile);

            throw new IOException(
                    "No permission to read the selected model file",
                    error
            );

        } catch (IOException error) {
            deleteTemporaryFile(temporaryFile);
            throw error;
        }

        if (!isValidModelFile(temporaryFile)) {
            deleteTemporaryFile(temporaryFile);

            throw new IOException(
                    "Invalid GGUF model file: "
                            + "the file is empty or has an invalid header"
            );
        }

        /*
         * Preserve the previous model until the new file
         * has been fully copied and validated.
         */
        deleteTemporaryFile(backupFile);

        boolean previousModelMoved = false;

        if (modelFile.exists()) {

            if (!modelFile.renameTo(backupFile)) {
                deleteTemporaryFile(temporaryFile);

                throw new IOException(
                        "Unable to preserve the existing model"
                );
            }

            previousModelMoved = true;
        }

        if (!temporaryFile.renameTo(modelFile)) {

            if (previousModelMoved) {
                backupFile.renameTo(modelFile);
            }

            deleteTemporaryFile(temporaryFile);

            throw new IOException(
                    "Unable to install the imported model"
            );
        }

        if (!isValidModelFile(modelFile)) {

            deleteTemporaryFile(modelFile);

            if (previousModelMoved) {
                backupFile.renameTo(modelFile);
            }

            throw new IOException(
                    "Imported model failed final validation"
            );
        }

        if (previousModelMoved) {
            deleteTemporaryFile(backupFile);
        }

        return modelFile.getCanonicalFile();
    }

    /**
     * Copies the source stream using a bounded memory buffer.
     *
     * The model is written to a temporary file first.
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

            /*
             * Request that copied model data be synchronized
             * to storage before the temporary file is accepted.
             */
            output.getFD().sync();
        }
    }

    /**
     * Validates the GGUF magic header.
     *
     * GGUF files begin with the four ASCII bytes "GGUF".
     * This check does not prove that the complete model can
     * be loaded by the native inference engine.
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

    private static void deleteTemporaryFile(File file) {

        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
