package com.tgc.sky.ui;

import com.tgc.sky.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

// Polls the public GET /cinema/state on the private server:
// {playing, url, title, startedAt, now}. No credential needed.
final class CinemaIO {
    static JSONObject state() throws Exception {
        URL endpoint = new URL("https", BuildConfig.SKY_SERVER_HOSTNAME, "/cinema/state");
        HttpsURLConnection c = (HttpsURLConnection) endpoint.openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(12000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("GET");
            if (c.getResponseCode() != 200) throw new IOException();
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count = 0, n;
                while ((n = in.read(buffer)) != -1) {
                    count += n;
                    if (count > 128 * 1024) throw new IOException("too large");
                    data.write(buffer, 0, n);
                }
            }
            return new JSONObject(data.toString("UTF-8"));
        } finally { c.disconnect(); }
    }
}
