package de.uniwue.zpd.dachs.larex.backend.util;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

public final class DownloadHeaders {

    private DownloadHeaders() {
    }

    public static HttpHeaders xml(String fileName) {
        return attachment(DownloadFileNames.sanitize(fileName, "document.xml"), MediaType.APPLICATION_XML);
    }

    public static HttpHeaders attachment(String fileName, MediaType contentType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(fileName)
                .build());
        if (contentType.getSubtype().equals("xml") || contentType.getSubtype().endsWith("+xml")) {
            headers.set("Content-Security-Policy", "sandbox; default-src 'none'; frame-ancestors 'none'");
        }
        headers.set("X-Content-Type-Options", "nosniff");
        return headers;
    }
}
