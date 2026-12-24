
package com.womomo8.livesub.translation;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.StampedLock;

/**
 * Manages the local VoxNexus GGUF translation model.
 *
 * Supports importing and downloading the model.
 * This class does not load or initialize the native engine.
 *
 * All download/import operations must run on a worker thread.
 */
public final class VoxNexusModelManager {

    private static final String MODEL_DIRECTORY =
            "models/voxnexus";

    private static final String MODEL_FILE_NAME =
            "VoxNexus-MT-0.6B-Q4_0.gguf";

    private static final String TEMP_FILE_NAME =
            MODEL_FILE_NAME + ".importing";

    private static final String DOWNLOAD_FILE_NAME =
            MODEL_FILE_NAME + ".download";

    private static final String BACKUP_FILE_NAME =
            MODEL_FILE_NAME + ".previous";

    private static final String DOWNLOAD_URL =
            "https://github.com/womomo8/VoxNexus-TV-Translator/releases/download/model-v1.0/VoxNexus-MT-0.6B-Q4_0.gguf";

    private static final String EXPECTED_SHA256 =
            "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97";

    private static final int COPY_BUFFER_SIZE =
            64 * 1024;

    private static final int CONNECT_TIMEOUT_MS =
            60 * 1000;

    private static final int READ_TIMEOUT_MS =
            180 * 1000;

    /*
     * Prevent concurrent imports/downloads from sharing
     * temporary and backup files.
     */
    private static final Object IMPORT_LOCK = new Object();

    /*
     * Protects the model file from replacement while an engine
     * holds a model-use lease.
     */
    private static final StampedLock MODEL_ACCESS_LOCK =
            new StampedLock();

    private VoxNexusModelManager() {
    }

    public interface DownloadListener {

        void onStatus(String message);

        void onProgress(long downloadedBytes, long totalBytes);
    }

    /** Acquires a lease that prevents model replacement until released. */
    public static ModelUseLease acquireModelUse() {
        long stamp = MODEL_ACCESS_LOCK.readLock();
        return new ModelUseLease(stamp);
    }

    public static final class ModelUseLease implements AutoCloseable {

        private final long stamp;

        private final AtomicBoolean released =
                new AtomicBoolean(false);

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
     * Returns true when the model exists, is readable,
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
     * Downloads the official VoxNexus model.
     *
     * The operation:
     * 1. Acquires the non-blocking model write lock.
     * 2. Downloads into a separate temporary file.
     * 3. Calculates SHA-256 while downloading.
     * 4. Checks the GGUF header.
     * 5. Safely replaces the installed model.
     *
     * This method must be called from a worker thread.
     *
     * @return the installed model file
     */
    public static File downloadModel(
            Context context,
            DownloadListener listener) throws IOException {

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

        long stamp = MODEL_ACCESS_LOCK.tryWriteLock();

        if (stamp == 0L) {
            throw new IOException(
                    "翻译模型正在使用，请先停止字幕服务，再下载或导入模型"
            );
        }

        try {
            synchronized (IMPORT_LOCK) {
                return downloadModelLocked(
                        appContext,
                        listener
                );
            }

        } finally {
            MODEL_ACCESS_LOCK.unlockWrite(stamp);
        }
    }

    private static File downloadModelLocked(
            Context appContext,
            DownloadListener listener) throws IOException {

        File modelFile = getModelFile(appContext);

        File directory = modelFile.getParentFile();

        if (directory == null) {
            throw new IOException(
                    "Invalid model directory"
            );
        }

        if (!directory.exists() && !directory.mkdirs()) {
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
                DOWNLOAD_FILE_NAME
        );

        File backupFile = new File(
                directory,
                BACKUP_FILE_NAME
        );

        deleteFileOrThrow(temporaryFile);

        HttpURLConnection connection = null;

        try {
            notifyStatus(listener, "正在连接模型下载服务器");

            URL url = new URL(DOWNLOAD_URL);

            connection =
                    (HttpURLConnection) url.openConnection();

            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty(
                    "User-Agent",
                    "LiveSub-AI/1.0"
            );

            connection.connect();

            int responseCode =
                    connection.getResponseCode();

            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException(
                        "模型服务器返回 HTTP "
                                + responseCode
                );
            }

            long totalBytes =
                    connection.getContentLengthLong();

            if (totalBytes == 0L) {
                throw new IOException(
                        "服务器返回了空模型文件"
                );
            }

            notifyStatus(listener, "正在下载中文翻译模型");

            MessageDigest digest = createSha256Digest();

            long downloadedBytes = 0L;

            byte[] buffer =
                    new byte[COPY_BUFFER_SIZE];

            try (InputStream input =
                         connection.getInputStream();

                 FileOutputStream output =
                         new FileOutputStream(temporaryFile, false)) {

                int count;

                while ((count = input.read(buffer)) != -1) {

                    if (count == 0) {
                        continue;
                    }

                    output.write(buffer, 0, count);

                    digest.update(buffer, 0, count);

                    downloadedBytes += count;

                    notifyProgress(
                            listener,
                            downloadedBytes,
                            totalBytes
                    );
                }

                output.flush();
                output.getFD().sync();
            }

            if (downloadedBytes == 0L) {
                throw new IOException(
                        "下载结果为空"
                );
            }

            if (totalBytes > 0L
                    && downloadedBytes != totalBytes) {

                throw new IOException(
                        "下载文件大小不完整：已接收 "
                                + downloadedBytes
                                + " 字节，预期 "
                                + totalBytes
                                + " 字节"
                );
            }

            notifyStatus(listener, "下载完成，正在校验 SHA-256");

            String actualSha256 =
                    toHexString(digest.digest());

            if (!EXPECTED_SHA256.equalsIgnoreCase(actualSha256)) {
                throw new IOException(
                        "模型 SHA-256 校验失败。"
                                + "文件可能损坏或下载源不正确。"
                );
            }

            if (!isValidModelFile(temporaryFile)) {
                throw new IOException(
                        "模型 GGUF 文件头校验失败"
                );
            }

            notifyStatus(listener, "校验通过，正在安装模型");

            installTemporaryFile(
                    temporaryFile,
                    modelFile,
                    backupFile
            );

            if (!isValidModelFile(modelFile)) {
                throw new IOException(
                        "安装后的模型文件校验失败"
                );
            }

            notifyStatus(listener, "中文翻译模型安装成功");

            return modelFile.getCanonicalFile();

        } catch (IOException error) {

            temporaryFile.delete();

            throw error;

        } finally {

            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Imports a model from an Android content URI.
     *
     * This method must be called from a worker thread.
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

        long stamp = MODEL_ACCESS_LOCK.tryWriteLock();

        if (stamp == 0L) {
            throw new IOException(
                    "翻译模型正在使用，请先停止字幕服务，再下载或导入模型"
            );
        }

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

        if (!directory.exists() && !directory.mkdirs()) {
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

        installTemporaryFile(
                temporaryFile,
                modelFile,
                backupFile
        );

        return modelFile.getCanonicalFile();
    }

    /**
     * Installs a validated temporary model file.
     * The caller must already hold the write lock and IMPORT_LOCK.
     */
    private static void installTemporaryFile(
            File temporaryFile,
            File modelFile,
            File backupFile) throws IOException {

        if (!isValidModelFile(temporaryFile)) {
            throw new IOException(
                    "Temporary model failed GGUF validation"
            );
        }

        /*
         * A stale backup must not be silently overwritten.
         */
        deleteFileOrThrow(backupFile);

        boolean previousModelMoved = false;

        if (modelFile.exists()) {

            if (!modelFile.renameTo(backupFile)) {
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
                    "Unable to install the new model"
            );
        }

        if (!isValidModelFile(modelFile)) {

            if (!modelFile.delete()) {
                throw new IOException(
                        "New model failed validation, "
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
                    "Installed model failed final validation"
            );
        }

        /*
         * The new model is installed and validated.
         * Failure to remove the backup does not invalidate
         * the installed model.
         */
        if (previousModelMoved) {
            backupFile.delete();
        }
    }

    /**
     * Restores the previous model.
     *
     * If restoration fails, the backup is deliberately retained.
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

        byte[] buffer =
                new byte[COPY_BUFFER_SIZE];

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

    private static MessageDigest createSha256Digest()
            throws IOException {

        try {
            return MessageDigest.getInstance("SHA-256");

        } catch (NoSuchAlgorithmException error) {
            throw new IOException(
                    "SHA-256 is not available",
                    error
            );
        }
    }

    private static String toHexString(byte[] bytes) {

        StringBuilder result =
                new StringBuilder(bytes.length * 2);

        for (byte value : bytes) {

            int unsigned =
                    value & 0xff;

            if (unsigned < 16) {
                result.append('0');
            }

            result.append(
                    Integer.toHexString(unsigned)
            );
        }

        return result.toString();
    }

    /**
     * Validates the four-byte GGUF magic header.
     *
     * This does not validate the complete model structure
     * or guarantee that the native engine can load it.
     */
    private static boolean isValidModelFile(File file) {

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

    private static void notifyStatus(
            DownloadListener listener,
            String message) {

        if (listener == null) {
            return;
        }

        try {
            listener.onStatus(message);
        } catch (RuntimeException ignored) {
            // UI callback errors must not corrupt file operations.
        }
    }

    private static void notifyProgress(
            DownloadListener listener,
            long downloadedBytes,
            long totalBytes) {

        if (listener == null) {
            return;
        }

        try {
            listener.onProgress(
                    downloadedBytes,
                    totalBytes
            );
        } catch (RuntimeException ignored) {
            // UI callback errors must not corrupt file operations.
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
