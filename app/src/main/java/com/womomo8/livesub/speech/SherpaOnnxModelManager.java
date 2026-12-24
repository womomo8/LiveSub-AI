
package com.womomo8.livesub.speech;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.StampedLock;

/**
 * Installs the sherpa-onnx streaming Zipformer English model.
 *
 * All operations are synchronous. Callers MUST run them on a worker thread.
 * A complete model is staged and validated before replacing the installed one.
 */
public final class SherpaOnnxModelManager {

    public static final String DIRECTORY =
            "models/english-streaming-zipformer";

    private static final String STAGING_DIRECTORY =
            DIRECTORY + ".download";

    private static final String BACKUP_DIRECTORY =
            DIRECTORY + ".previous";

    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 60000;
    private static final int READ_TIMEOUT_MS = 180000;

    // The ASR lease prevents replacement while the native engine uses the model.
    private static final StampedLock MODEL_ACCESS_LOCK =
            new StampedLock();

    private static final ModelPart[] PARTS = new ModelPart[]{

            new ModelPart(
                    "encoder-epoch-99-avg-1.int8.onnx",
                    "https://huggingface.co/csukuangfj/"
                            + "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"
                            + "/resolve/main/encoder-epoch-99-avg-1.int8.onnx",
                    "3810755ce7c3ab26b42a8bcf39d191308fa27fb0f53358823ba46141d03b7eb3"
            ),

            new ModelPart(
                    "decoder-epoch-99-avg-1.onnx",
                    "https://huggingface.co/csukuangfj/"
                            + "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"
                            + "/resolve/main/decoder-epoch-99-avg-1.onnx",
                    "45a7f940ecfb53d89fa270ad11b88b961e53a317203eb24b1c8e95ed208b0f30"
            ),

            new ModelPart(
                    "joiner-epoch-99-avg-1.int8.onnx",
                    "https://huggingface.co/csukuangfj/"
                            + "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"
                            + "/resolve/main/joiner-epoch-99-avg-1.int8.onnx",
                    "e085d73b593cf9b0707f370dbd656d58327d3fe36d80d849202ef81df02cb01e"
            ),

            new ModelPart(
                    "tokens.txt",
                    "https://huggingface.co/csukuangfj/"
                            + "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"
                            + "/resolve/main/tokens.txt",
                    null
            )
    };

    private SherpaOnnxModelManager() {
    }

    public static ModelUseLease acquireModelUse() {
        return new ModelUseLease(MODEL_ACCESS_LOCK.readLock());
    }

    /**
     * Validates the installed model and reserves it for ASR use.
     * Call this on a worker thread.
     */
    public static ModelUseLease acquireValidatedModelUse(Context context)
            throws IOException {

        long stamp = MODEL_ACCESS_LOCK.readLock();
        boolean transferred = false;

        try {
            File directory = getModelDirectory(context);

            if (!validateDirectory(directory)) {
                throw new IOException(
                        "英文识别模型缺失或校验失败，请先下载或导入完整模型"
                );
            }

            ModelUseLease lease = new ModelUseLease(stamp);
            transferred = true;
            return lease;

        } finally {
            if (!transferred) {
                MODEL_ACCESS_LOCK.unlockRead(stamp);
            }
        }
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

    private static long acquireModelUpdate() throws IOException {

        long stamp = MODEL_ACCESS_LOCK.tryWriteLock();

        if (stamp == 0L) {
            throw new IOException(
                    "英文识别服务正在使用模型，请先停止字幕服务，再下载或替换英文模型"
            );
        }

        return stamp;
    }

    /**
     * onProgress remains the single abstract method, so existing lambda
     * listeners remain source-compatible.
     */
    public interface ProgressListener {

        void onProgress(
                String fileName,
                int completedFiles,
                int totalFiles,
                long downloadedBytes,
                long totalBytes
        );

        /**
         * Optional operation-stage notification.
         */
        default void onStatus(String message) {
        }
    }

    private static void notifyStatus(
            ProgressListener listener,
            String message) {

        if (listener == null) {
            return;
        }

        try {
            listener.onStatus(message);
        } catch (RuntimeException ignored) {
            // UI callback failures must not interrupt model installation.
        }
    }

    private static void notifyProgress(
            ProgressListener listener,
            String fileName,
            int completedFiles,
            int totalFiles,
            long downloadedBytes,
            long totalBytes) {

        if (listener == null) {
            return;
        }

        try {
            listener.onProgress(
                    fileName,
                    completedFiles,
                    totalFiles,
                    downloadedBytes,
                    totalBytes
            );
        } catch (RuntimeException ignored) {
            // UI callback failures must not interrupt the download.
        }
    }

    public static File getModelDirectory(Context context)
            throws IOException {

        if (context == null) {
            throw new IllegalArgumentException(
                    "Context cannot be null"
            );
        }

        Context appContext = context.getApplicationContext();

        if (appContext == null) {
            throw new IllegalArgumentException(
                    "Application context cannot be null"
            );
        }

        return new File(
                appContext.getFilesDir(),
                DIRECTORY
        ).getCanonicalFile();
    }

    public static boolean hasValidModel(Context context) {

        long stamp = MODEL_ACCESS_LOCK.readLock();

        try {
            return validateDirectory(
                    getModelDirectory(context)
            );

        } catch (Exception ignored) {
            return false;

        } finally {
            MODEL_ACCESS_LOCK.unlockRead(stamp);
        }
    }

    /**
     * Downloads the four official model files.
     * tokens.txt is checked structurally.
     */
    public static File download(
            Context context,
            ProgressListener listener) throws IOException {

        if (context == null
                || context.getApplicationContext() == null) {
            throw new IllegalArgumentException(
                    "Context cannot be null"
            );
        }

        long lockStamp = acquireModelUpdate();

        try {
            synchronized (SherpaOnnxModelManager.class) {

                notifyStatus(
                        listener,
                        "正在准备英文模型下载"
                );

                File base = context
                        .getApplicationContext()
                        .getFilesDir();

                File stage = new File(
                        base,
                        STAGING_DIRECTORY
                );

                recreateDirectory(stage);

                long totalDownloaded = 0L;
                int completed = 0;

                for (ModelPart part : PARTS) {

                    File target = new File(
                            stage,
                            part.name
                    );

                    downloadOne(
                            part,
                            target,
                            listener,
                            completed,
                            PARTS.length
                    );

                    totalDownloaded += target.length();
                    completed++;

                    notifyProgress(
                            listener,
                            part.name,
                            completed,
                            PARTS.length,
                            totalDownloaded,
                            -1L
                    );
                }

                notifyStatus(
                        listener,
                        "正在检查英文模型文件完整性"
                );

                if (!validateDirectory(stage)) {
                    throw new IOException(
                            "英文模型完整性检查失败"
                    );
                }

                notifyStatus(
                        listener,
                        "模型文件校验通过，正在安装英文模型"
                );

                File installed = replaceDirectory(
                        base,
                        stage
                );

                notifyStatus(
                        listener,
                        "正在验证安装后的英文模型"
                );

                if (!validateDirectory(installed)) {
                    throw new IOException(
                            "安装后的英文模型校验失败"
                    );
                }

                notifyStatus(
                        listener,
                        "英文模型下载、校验和安装成功"
                );

                return installed;
            }

        } finally {
            MODEL_ACCESS_LOCK.unlockWrite(lockStamp);
        }
    }

    /**
     * Imports four selected files.
     * The file names must match the model contract.
     */
    public static File importFiles(
            Context context,
            List<Uri> selectedUris) throws IOException {

        if (context == null
                || selectedUris == null
                || selectedUris.size() != 4) {

            throw new IOException(
                    "请选择英文模型的四个文件：encoder、decoder、joiner、tokens.txt"
            );
        }

        long lockStamp = acquireModelUpdate();

        try {
            synchronized (SherpaOnnxModelManager.class) {

                Context app = context.getApplicationContext();

                File base = app.getFilesDir();

                File stage = new File(
                        base,
                        STAGING_DIRECTORY
                );

                recreateDirectory(stage);

                ContentResolver resolver =
                        app.getContentResolver();

                boolean[] found = new boolean[4];

                for (Uri uri : selectedUris) {

                    String name = queryDisplayName(
                            resolver,
                            uri
                    );

                    int index = indexOf(name);

                    if (index < 0 || found[index]) {
                        throw new IOException(
                                "文件名不正确或重复：" + name
                        );
                    }

                    found[index] = true;

                    try (InputStream in =
                                 resolver.openInputStream(uri)) {

                        if (in == null) {
                            throw new IOException(
                                    "无法读取文件：" + name
                            );
                        }

                        copy(
                                in,
                                new File(stage, PARTS[index].name)
                        );
                    }
                }

                for (boolean value : found) {
                    if (!value) {
                        throw new IOException(
                                "所选文件不完整"
                        );
                    }
                }

                if (!validateDirectory(stage)) {
                    throw new IOException(
                            "英文模型文件校验失败"
                    );
                }

                File installed = replaceDirectory(
                        base,
                        stage
                );

                if (!validateDirectory(installed)) {
                    throw new IOException(
                            "安装后校验失败"
                    );
                }

                return installed;
            }

        } finally {
            MODEL_ACCESS_LOCK.unlockWrite(lockStamp);
        }
    }

    private static void downloadOne(
            ModelPart part,
            File target,
            ProgressListener listener,
            int completed,
            int total) throws IOException {

        HttpURLConnection connection = null;

        try {
            notifyStatus(
                    listener,
                    "正在连接下载服务器：" + part.name
            );

            connection = (HttpURLConnection)
                    new URL(part.url).openConnection();

            connection.setConnectTimeout(
                    CONNECT_TIMEOUT_MS
            );

            connection.setReadTimeout(
                    READ_TIMEOUT_MS
            );

            connection.setInstanceFollowRedirects(true);

            connection.setRequestProperty(
                    "User-Agent",
                    "LiveSub-AI/0.1"
            );

            int code = connection.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new IOException(
                        "下载失败 HTTP "
                                + code
                                + "："
                                + part.name
                );
            }

            long contentLength =
                    connection.getContentLengthLong();

            notifyStatus(
                    listener,
                    "已连接，正在下载：" + part.name
            );

            try (InputStream in = connection.getInputStream();
                 FileOutputStream out =
                         new FileOutputStream(target, false)) {

                byte[] buffer = new byte[BUFFER_SIZE];

                long downloaded = 0L;

                int count;

                while ((count = in.read(buffer)) != -1) {

                    if (count == 0) {
                        continue;
                    }

                    out.write(
                            buffer,
                            0,
                            count
                    );

                    downloaded += count;

                    notifyProgress(
                            listener,
                            part.name,
                            completed,
                            total,
                            downloaded,
                            contentLength
                    );
                }

                out.flush();
                out.getFD().sync();
            }

            notifyStatus(
                    listener,
                    "下载完成，正在校验文件：" + part.name
            );

            if (part.sha256 != null) {

                String actualSha256 = sha256(target);

                if (!part.sha256.equals(actualSha256)) {
                    throw new IOException(
                            "SHA-256 校验失败：" + part.name
                    );
                }

                notifyStatus(
                        listener,
                        "文件校验通过：" + part.name
                );

            } else {

                notifyStatus(
                        listener,
                        "文件下载完成，稍后进行结构校验：" + part.name
                );
            }

        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static boolean validateDirectory(File dir) {

        if (dir == null || !dir.isDirectory()) {
            return false;
        }

        for (ModelPart part : PARTS) {

            File file = new File(
                    dir,
                    part.name
            );

            if (!file.isFile()
                    || !file.canRead()
                    || file.length() == 0) {
                return false;
            }

            try {
                if (part.sha256 != null
                        && !part.sha256.equals(sha256(file))) {
                    return false;
                }

            } catch (Exception e) {
                return false;
            }
        }

        File tokens = new File(
                dir,
                "tokens.txt"
        );

        try (BufferedReader reader =
                     new BufferedReader(
                             new InputStreamReader(
                                     new FileInputStream(tokens),
                                     "UTF-8"
                             )
                     )) {

            String first = reader.readLine();

            String line;
            String last = first;

            int count = first == null ? 0 : 1;

            while ((line = reader.readLine()) != null) {
                last = line;
                count++;
            }

            return count >= 500
                    && first != null
                    && first.trim().equals("<blk> 0")
                    && last != null
                    && last.trim().equals("#1 501");

        } catch (Exception e) {
            return false;
        }
    }

    private static File replaceDirectory(
            File base,
            File stage) throws IOException {

        File target = new File(
                base,
                DIRECTORY
        );

        File backup = new File(
                base,
                BACKUP_DIRECTORY
        );

        if (!validateDirectory(stage)) {
            throw new IOException(
                    "待安装的英文模型不完整，已取消替换"
            );
        }

        /*
         * Recover safely from an interrupted previous replacement.
         * Never delete the only remaining valid model directory.
         */
        if (backup.exists()) {

            boolean targetValid =
                    validateDirectory(target);

            boolean backupValid =
                    validateDirectory(backup);

            if (targetValid) {

                deleteRecursively(backup);

            } else if (backupValid) {

                if (target.exists()) {
                    deleteRecursively(target);
                }

                if (!backup.renameTo(target)) {
                    throw new IOException(
                            "无法恢复上次替换前的英文模型；备份仍保留在："
                                    + backup.getAbsolutePath()
                    );
                }

            } else {

                throw new IOException(
                        "发现上次模型替换遗留目录，无法确认备份有效；"
                                + "为避免丢失模型，已停止替换。"
                                + "请保留目录："
                                + backup.getAbsolutePath()
                );
            }
        }

        boolean movedOld = false;

        if (target.exists()) {

            if (!target.renameTo(backup)) {
                throw new IOException(
                        "无法备份当前英文模型"
                );
            }

            movedOld = true;
        }

        if (!stage.renameTo(target)) {

            if (movedOld && !backup.renameTo(target)) {
                throw new IOException(
                        "安装失败，旧模型仍保留在："
                                + backup.getAbsolutePath()
                );
            }

            throw new IOException(
                    "无法切换英文模型目录"
            );
        }

        if (!validateDirectory(target)) {

            deleteRecursively(target);

            if (movedOld && !backup.renameTo(target)) {
                throw new IOException(
                        "新模型校验失败；旧模型仍保留在："
                                + backup.getAbsolutePath()
                );
            }

            throw new IOException(
                    "安装后的模型校验失败，已恢复旧模型"
            );
        }

        if (movedOld) {

            try {
                deleteRecursively(backup);

            } catch (IOException ignored) {
                // Keep the valid installed model.
                // The backup can be cleaned later.
            }
        }

        return target;
    }

    private static void recreateDirectory(File dir)
            throws IOException {

        deleteRecursively(dir);

        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException(
                    "无法创建模型暂存目录"
            );
        }
    }

    private static void copy(
            InputStream in,
            File file) throws IOException {

        byte[] buffer = new byte[BUFFER_SIZE];

        try (FileOutputStream out =
                     new FileOutputStream(file, false)) {

            int n;

            while ((n = in.read(buffer)) != -1) {
                if (n > 0) {
                    out.write(buffer, 0, n);
                }
            }

            out.flush();
            out.getFD().sync();
        }
    }

    private static String sha256(File file)
            throws IOException {

        try {
            MessageDigest digest =
                    MessageDigest.getInstance("SHA-256");

            byte[] buffer = new byte[BUFFER_SIZE];

            try (InputStream in =
                         new FileInputStream(file)) {

                int n;

                while ((n = in.read(buffer)) != -1) {
                    if (n > 0) {
                        digest.update(
                                buffer,
                                0,
                                n
                        );
                    }
                }
            }

            StringBuilder out = new StringBuilder();

            for (byte b : digest.digest()) {
                out.append(
                        String.format(
                                Locale.US,
                                "%02x",
                                b & 0xff
                        )
                );
            }

            return out.toString();

        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static int indexOf(String name) {

        if (name == null) {
            return -1;
        }

        for (int i = 0; i < PARTS.length; i++) {

            if (PARTS[i].name.equals(name)) {
                return i;
            }
        }

        return -1;
    }

    private static String queryDisplayName(
            ContentResolver resolver,
            Uri uri) throws IOException {

        Cursor cursor = resolver.query(
                uri,
                new String[]{"_display_name"},
                null,
                null,
                null
        );

        if (cursor == null) {
            throw new IOException(
                    "无法读取所选文件名"
            );
        }

        try {
            if (!cursor.moveToFirst()) {
                throw new IOException(
                        "无法读取所选文件名"
                );
            }

            return cursor.getString(0);

        } finally {
            cursor.close();
        }
    }

    private static void deleteRecursively(File file)
            throws IOException {

        if (file == null || !file.exists()) {
            return;
        }

        if (file.isDirectory()) {

            File[] children = file.listFiles();

            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }

        if (!file.delete()) {
            throw new IOException(
                    "无法删除暂存文件："
                            + file.getAbsolutePath()
            );
        }
    }

    private static final class ModelPart {

        final String name;
        final String url;
        final String sha256;

        ModelPart(
                String name,
                String url,
                String sha256) {

            this.name = name;
            this.url = url;
            this.sha256 = sha256;
        }
    }
}
