
package com.yourname.fileshare;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.webkit.WebView;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class NativeFileUploader {

    private static final String FIELD_NAME = "files";
    private static final int BUFFER_SIZE = 64 * 1024;

    public static void upload(Context context, WebView webView, Uri uri) {
        if (uri == null) {
            notifyResult(webView, "", false, "Không nhận được URI file");
            return;
        }

        final String fileName = getFileName(context, uri);

        new Thread(() -> {
            File tempFile = null;
            HttpURLConnection connection = null;

            try {
                String pageUrl = webView.getUrl();

                if (pageUrl == null ||
                        !(pageUrl.startsWith("http://") ||
                          pageUrl.startsWith("https://"))) {
                    throw new Exception("Không xác định được địa chỉ Server");
                }

                URL currentUrl = new URL(pageUrl);
                String uploadUrl = currentUrl.getProtocol() + "://" +
                        currentUrl.getAuthority() + "/api/upload";

                // Sao chép nội dung URI vào file tạm để biết chính xác kích thước.
                tempFile = new File(
                        context.getCacheDir(),
                        "upload_" + UUID.randomUUID()
                );

                try (
                        InputStream input = context.getContentResolver()
                                .openInputStream(uri);
                        OutputStream output = new FileOutputStream(tempFile)
                ) {
                    if (input == null) {
                        throw new Exception("Không thể mở nội dung file");
                    }

                    byte[] buffer = new byte[BUFFER_SIZE];
                    int count;

                    while ((count = input.read(buffer)) != -1) {
                        output.write(buffer, 0, count);
                    }
                }

                if (!tempFile.exists() || tempFile.length() == 0) {
                    throw new Exception("File rỗng hoặc không đọc được");
                }

                String boundary = "----AndroidFileShare" +
                        UUID.randomUUID().toString().replace("-", "");

                String safeName = fileName
                        .replace("\\", "_")
                        .replace("\"", "_")
                        .replace("\r", "_")
                        .replace("\n", "_");

                String header =
                        "--" + boundary + "\r\n" +
                        "Content-Disposition: form-data; name=\"" +
                        FIELD_NAME + "\"; filename=\"" +
                        safeName + "\"\r\n" +
                        "Content-Type: application/octet-stream\r\n\r\n";

                String footer = "\r\n--" + boundary + "--\r\n";

                byte[] headerBytes =
                        header.getBytes(StandardCharsets.UTF_8);

                byte[] footerBytes =
                        footer.getBytes(StandardCharsets.UTF_8);

                long contentLength =
                        headerBytes.length +
                        tempFile.length() +
                        footerBytes.length;

                connection = (HttpURLConnection)
                        new URL(uploadUrl).openConnection();

                connection.setRequestMethod("POST");
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(300000);
                connection.setDoOutput(true);
                connection.setDoInput(true);
                connection.setUseCaches(false);

                connection.setRequestProperty(
                        "Content-Type",
                        "multipart/form-data; boundary=" + boundary
                );

                connection.setRequestProperty(
                        "Connection",
                        "Keep-Alive"
                );

                connection.setFixedLengthStreamingMode(contentLength);

                long totalToSend = tempFile.length();
                long sent = 0;

                try (OutputStream output = connection.getOutputStream()) {

                    output.write(headerBytes);

                    try (InputStream input =
                                 new FileInputStream(tempFile)) {

                        byte[] buffer = new byte[BUFFER_SIZE];
                        int count;

                        while ((count = input.read(buffer)) != -1) {
                            output.write(buffer, 0, count);
                            sent += count;

                            int percent = (int)
                                    ((sent * 100) / totalToSend);

                            notifyProgress(
                                    webView,
                                    fileName,
                                    Math.min(percent, 99)
                            );
                        }
                    }

                    output.write(footerBytes);
                    output.flush();
                }

                int responseCode = connection.getResponseCode();

                InputStream responseStream =
                        responseCode >= 200 && responseCode < 400
                                ? connection.getInputStream()
                                : connection.getErrorStream();

                StringBuilder response = new StringBuilder();

                if (responseStream != null) {
                    try (InputStream input = responseStream) {
                        byte[] buffer = new byte[4096];
                        int count;

                        while ((count = input.read(buffer)) != -1) {
                            response.append(
                                    new String(
                                            buffer,
                                            0,
                                            count,
                                            StandardCharsets.UTF_8
                                    )
                            );
                        }
                    }
                }

                if (responseCode < 200 || responseCode >= 300) {
                    throw new Exception(
                            "Server trả về HTTP " + responseCode +
                            ": " + response
                    );
                }

                JSONObject result = new JSONObject(response.toString());

                if (!result.optBoolean("ok", false)) {
                    throw new Exception(
                            result.optString(
                                    "error",
                                    "Server không nhận được file"
                            )
                    );
                }

                notifyResult(webView, fileName, true, "Upload thành công!");

            } catch (Exception e) {
                String message = e.getMessage();

                if (message == null) {
                    message = "Lỗi không xác định khi upload";
                }

                notifyResult(webView, fileName, false, message);

            } finally {
                if (connection != null) {
                    connection.disconnect();
                }

                if (tempFile != null && tempFile.exists()) {
                    tempFile.delete();
                }
            }

        }).start();
    }

    private static String getFileName(Context context, Uri uri) {
        String name = null;

        try (Cursor cursor = context.getContentResolver().query(
                uri,
                null,
                null,
                null,
                null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME
                );

                if (index >= 0) {
                    name = cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
        }

        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }

        if (name == null || name.trim().isEmpty()) {
            name = "uploaded_file";
        }

        return name;
    }

    private static void notifyProgress(
            WebView webView,
            String fileName,
            int percent
    ) {
        String name = JSONObject.quote(fileName);

        String js =
                "(function() {" +
                "var box=document.getElementById('progressBox');" +
                "var bar=document.getElementById('progressBar');" +
                "var label=document.getElementById('progressFileName');" +
                "var percent=document.getElementById('progressPercent');" +
                "if(box) box.style.display='block';" +
                "if(label) label.textContent=" + name + ";" +
                "if(bar) bar.style.width='" + percent + "%';" +
                "if(percent) percent.textContent='" + percent + "%';" +
                "})();";

        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private static void notifyResult(
            WebView webView,
            String fileName,
            boolean success,
            String message
    ) {
        String name = JSONObject.quote(fileName);
        String msg = JSONObject.quote(message);

        String js =
                "(function() {" +
                "var box=document.getElementById('progressBox');" +
                "var bar=document.getElementById('progressBar');" +
                "var percent=document.getElementById('progressPercent');" +
                "var cancel=document.getElementById('btnCancelProgress');" +
                "if(box) box.style.display='block';" +
                "if(bar) {" +
                "bar.style.width='" + (success ? "100%" : "0%") + "';" +
                "bar.style.background='" +
                (success ? "#4CAF50" : "#f44336") + "';" +
                "}" +
                "if(percent) percent.textContent=" +
                JSONObject.quote(success ? "Hoàn tất!" : "Thất bại");" +
                "if(cancel) cancel.style.display='none';" +
                "if(typeof showToast==='function') showToast(" + msg + ");" +
                "if(" + success + " && typeof loadFileList==='function') loadFileList();" +
                "setTimeout(function(){if(box) box.style.display='none';},3000);" +
                "})();";

        webView.post(() -> webView.evaluateJavascript(js, null));
    }
}
