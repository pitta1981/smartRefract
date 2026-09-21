package it.vs30.welcome;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.openide.modules.ModuleInfo;
import org.openide.util.Lookup;

/**
 * Traccia l'utilizzo del software in modo anonimo e non bloccante.
 * Trattandosi di software open-source, non usa segreti fittizi nel codice,
 * ma include un debounce locale a 24 ore per limitare il traffico e le chiamate di rete.
 */
public final class TelemetryClient {

    private static final Logger LOG = Logger.getLogger(TelemetryClient.class.getName());

    private static final String TELEMETRY_URL = "https://www.vs30.it/smartrefract/telemetry.php";
    private static final String CLIENT_ID_FILE = "client_id.txt";
    private static final String LAST_PING_FILE = "last_ping.txt";
    private static final long PING_INTERVAL_MS = 24L * 60L * 60L * 1000L; // 24 ore

    private TelemetryClient() {}

    /**
     * Esegue il ping in background senza mai bloccare l'avvio o l'interfaccia.
     * Esegue la richiesta solo se sono trascorse almeno 24 ore dall'ultimo ping.
     */
    public static void sendStartupPingAsync() {
        Thread t = new Thread(() -> {
            try {
                if (shouldSendPing()) {
                    sendStartupPing();
                }
            } catch (Throwable ex) {
                LOG.log(Level.WARNING, "Telemetry ping failed", ex);
            }
        }, "smartRefract-telemetry");
        t.setDaemon(true);
        t.start();
    }

    private static boolean shouldSendPing() {
        File dataDir = getDataDir();
        File pingFile = new File(dataDir, LAST_PING_FILE);
        if (pingFile.exists()) {
            try (BufferedReader br = new BufferedReader(new FileReader(pingFile))) {
                String line = br.readLine();
                if (line != null) {
                    long lastPing = Long.parseLong(line.trim());
                    long now = System.currentTimeMillis();
                    if (now - lastPing < PING_INTERVAL_MS) {
                        return false; // Già inviato nelle ultime 24 ore
                    }
                }
            } catch (Exception ignored) {}
        }
        return true;
    }

    private static void markPingSent() {
        File dataDir = getDataDir();
        File pingFile = new File(dataDir, LAST_PING_FILE);
        try (FileWriter fw = new FileWriter(pingFile, false)) {
            fw.write(Long.toString(System.currentTimeMillis()) + "\n");
        } catch (IOException ignored) {}
    }

    private static void sendStartupPing() {
        String clientId = getOrCreateClientId();
        String moduleVersions = getModulesSummary();

        HttpURLConnection conn = null;
        try {
            URL url = new URL(TELEMETRY_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "smartRefract-Client");
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");

            StringBuilder postData = new StringBuilder();
            appendParam(postData, "uuid", clientId);
            appendParam(postData, "modules", moduleVersions);

            byte[] bytes = postData.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
                os.flush();
            }

            int responseCode = conn.getResponseCode();
            if (responseCode >= 200 && responseCode < 300) {
                markPingSent();
                LOG.log(Level.WARNING, "Telemetry ping sent successfully");
            } else {
                LOG.log(Level.WARNING, "Telemetry ping returned HTTP {0}", responseCode);
            }
        } catch (Exception ex) {
            // Non chiamiamo markPingSent qui se fallisce la connessione,
            // così al prossimo avvio ritenterà non appena il software/rete è a posto
            LOG.log(Level.WARNING, "Telemetry ping failed", ex);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void appendParam(StringBuilder sb, String key, String value) throws UnsupportedEncodingException {
        if (sb.length() > 0) {
            sb.append("&");
        }
        sb.append(URLEncoder.encode(key, "UTF-8"))
          .append("=")
          .append(URLEncoder.encode(value != null ? value : "", "UTF-8"));
    }

    private static File getDataDir() {
        String userHome = System.getProperty("user.home", ".");
        File dir = new File(userHome, "smartRefract-data");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static synchronized String getOrCreateClientId() {
        File file = new File(getDataDir(), CLIENT_ID_FILE);
        if (file.exists() && file.length() > 0) {
            try (BufferedReader br = new BufferedReader(new FileReader(file))) {
                String line = br.readLine();
                if (line != null && !line.trim().isEmpty()) {
                    return line.trim();
                }
            } catch (IOException ignored) {}
        }

        String newUuid = UUID.randomUUID().toString();
        try (FileWriter fw = new FileWriter(file, false)) {
            fw.write(newUuid + "\n");
        } catch (IOException ignored) {}
        return newUuid;
    }

    private static String getModulesSummary() {
        StringBuilder sb = new StringBuilder();
        try {
            for (ModuleInfo m : Lookup.getDefault().lookupAll(ModuleInfo.class)) {
                String cnb = m.getCodeNameBase();
                if (cnb.startsWith("it.vs30") || cnb.startsWith("org.myorg")) {
                    if (sb.length() > 0) {
                        sb.append("; ");
                    }
                    sb.append(cnb).append(":").append(m.getSpecificationVersion());
                }
            }
        } catch (Throwable ignored) {}

        if (sb.length() == 0) {
            sb.append("smartRefract:2025.0");
        }
        return sb.toString();
    }
}
