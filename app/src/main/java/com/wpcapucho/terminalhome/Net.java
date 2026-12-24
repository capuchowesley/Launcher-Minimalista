package com.wpcapucho.terminalhome;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Utilidades de rede com limites de segurança:
 * - HTTP só via HTTPS, com timeout e teto de tamanho;
 * - host validado por regex estrita antes de qualquer processo/socket;
 * - nenhum shell: processos são executados com argumentos separados.
 */
final class Net {

    static final Pattern HOST = Pattern.compile(
            "^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$");
    static final Pattern IPV4 = Pattern.compile(
            "^((25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)$");

    interface Sink {
        void line(String s);

        boolean cancelled();
    }

    static boolean validHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return false;
        if (host.startsWith("-") || host.contains("..")) return false;
        return HOST.matcher(host).matches();
    }

    static final class HttpResult {
        int status;
        String body = "";
        String contentType = "";
        long millis;
        boolean truncated;
    }

    /** GET HTTPS com timeout e limite de bytes. Lança Exception com mensagem legível. */
    static HttpResult httpsGet(String urlText, int maxBytes, int timeoutMs) throws Exception {
        URL url = new URL(urlText);
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IllegalArgumentException("só URLs https:// são permitidas");
        }
        long start = System.currentTimeMillis();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "LauncherMinimalista/2.4.2 (Android)");
        conn.setRequestProperty("Accept", "*/*");
        try {
            HttpResult r = new HttpResult();
            r.status = conn.getResponseCode();
            r.contentType = String.valueOf(conn.getContentType());
            InputStream in = r.status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (total + n > maxBytes) {
                        buf.write(chunk, 0, Math.max(0, maxBytes - total));
                        r.truncated = true;
                        break;
                    }
                    buf.write(chunk, 0, n);
                    total += n;
                }
                in.close();
                r.body = buf.toString(StandardCharsets.UTF_8.name());
            }
            r.millis = System.currentTimeMillis() - start;
            return r;
        } finally {
            conn.disconnect();
        }
    }

    /** Mede download HTTPS (para speedtest). Retorna bytes lidos; tempo via array. */
    static long httpsDownload(String urlText, int maxBytes, int timeoutMs, long[] elapsedMs)
            throws Exception {
        URL url = new URL(urlText);
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IllegalArgumentException("só URLs https:// são permitidas");
        }
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", "LauncherMinimalista/2.4.2 (Android)");
        try {
            int status = conn.getResponseCode();
            if (status >= 400) throw new Exception("HTTP " + status);
            long start = System.nanoTime();
            long total = 0;
            try (InputStream in = conn.getInputStream()) {
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) != -1 && total < maxBytes) {
                    total += n;
                }
            }
            elapsedMs[0] = (System.nanoTime() - start) / 1_000_000L;
            return total;
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Ping ICMP real usando o binário do sistema, sem shell:
     * o host já validado entra como um único argumento.
     * Retorna o processo criado (para cancelamento) via holder.
     */
    static void ping(String host, int count, int ttl, Sink sink, Process[] holder)
            throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("/system/bin/ping");
        cmd.add("-c");
        cmd.add(String.valueOf(count));
        cmd.add("-W");
        cmd.add("2");
        if (ttl > 0) {
            cmd.add("-t");
            cmd.add(String.valueOf(ttl));
        }
        cmd.add(host);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        if (holder != null) holder[0] = p;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (sink.cancelled()) {
                    p.destroy();
                    break;
                }
                sink.line(line);
            }
        }
        p.waitFor();
    }

    /** Tempo de conexão TCP (ms) ou -1 se falhar. */
    static long tcpConnectMs(String host, int port, int timeoutMs) {
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return (System.nanoTime() - start) / 1_000_000L;
        } catch (Exception e) {
            return -1;
        }
    }

    static boolean tcpOpen(String host, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * WHOIS clássico (porta 43, texto puro — o chamador avisa o usuário).
     * Segue uma referência (refer:) para o servidor do registro, se houver.
     */
    static String whois(String domain, Sink sink) throws Exception {
        String first = whoisQuery("whois.iana.org", domain, 32 * 1024);
        String refer = null;
        for (String line : first.split("\n")) {
            String t = line.trim().toLowerCase(java.util.Locale.ROOT);
            if (t.startsWith("refer:")) {
                refer = line.substring(line.indexOf(':') + 1).trim();
                break;
            }
        }
        if (refer != null && validHost(refer) && !sink.cancelled()) {
            sink.line("consultando " + refer + " ...");
            try {
                return whoisQuery(refer, domain, 48 * 1024);
            } catch (Exception e) {
                sink.line("(falha no servidor indicado: " + e.getMessage() + ")");
                return first;
            }
        }
        return first;
    }

    private static String whoisQuery(String server, String query, int maxBytes) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(server, 43), 8000);
            socket.setSoTimeout(8000);
            OutputStream out = socket.getOutputStream();
            out.write((query + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) != -1 && buf.size() < maxBytes) {
                buf.write(chunk, 0, Math.min(n, maxBytes - buf.size()));
            }
            return buf.toString(StandardCharsets.UTF_8.name());
        }
    }

    static InetAddress[] resolve(String host) throws Exception {
        return InetAddress.getAllByName(host);
    }

    private Net() {
    }
}
