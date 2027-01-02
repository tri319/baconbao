package com.deskanywhere.network;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-Speed Zero-Install Public Internet Reverse Tunnel powered by Windows built-in OpenSSH.
 * 1. Primary: Pinggy Asia-Pacific Edge (a.pinggy.io:443 -> https://<id>.run.pinggy-free.link, ~300-1000+ KB/s, low RTT).
 * 2. Fallback 1: Serveo (serveo.net:22 -> https://<id>.serveousercontent.com).
 * 3. Fallback 2: Localhost.run (nokey@localhost.run:22 -> https://<id>.app.lhr.life).
 */
public final class InternetTunnelService {

    private static final Pattern ANSI_ESCAPE = Pattern.compile("\\u001B\\[[0-9;]*[a-zA-Z]");
    private static final Pattern PUBLIC_URL_PATTERN = Pattern.compile(
            "https://([a-zA-Z0-9.-]+\\.(?:pinggy-free\\.link|pinggy\\.link|free\\.pinggy\\.net|serveousercontent\\.com|serveo\\.net|lhr\\.life))"
    );

    public interface TunnelObserver {
        void onTunnelStarting();

        void onTunnelActive(String publicDomain, String httpsUrl);

        void onTunnelError(String reason);

        void onTunnelStopped();
    }

    private final AtomicBoolean active = new AtomicBoolean(false);
    private volatile Process sshProcess;
    private volatile String currentDomain = "";
    private volatile String currentHttpsUrl = "";

    public InternetTunnelService() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "DeskAnywhere-Tunnel-Cleanup"));
    }

    public boolean isActive() {
        return active.get() && sshProcess != null && sshProcess.isAlive();
    }

    public String getCurrentDomain() {
        return currentDomain;
    }

    public String getCurrentHttpsUrl() {
        return currentHttpsUrl;
    }

    public synchronized void startAsync(int localPort, TunnelObserver observer) {
        stop();
        active.set(true);
        if (observer != null) {
            observer.onTunnelStarting();
        }

        Thread launcher = new Thread(() -> runTunnelWithFallback(localPort, observer), "DeskAnywhere-InternetTunnel");
        launcher.setDaemon(true);
        launcher.start();
    }

    public synchronized void stop() {
        active.set(false);
        currentDomain = "";
        currentHttpsUrl = "";
        Process proc = this.sshProcess;
        this.sshProcess = null;
        if (proc != null) {
            proc.destroyForcibly();
        }
    }

    private void runTunnelWithFallback(int localPort, TunnelObserver observer) {
        boolean established = false;

        // 1. Primary: High-bandwidth Asia-Pacific tunnel over port 443 (a.pinggy.io)
        Path sshKey = ensureLocalTunnelKey();
        if (sshKey != null && active.get()) {
            established = runSingleProvider(localPort, "a.pinggy.io", 443, "-R0:127.0.0.1:" + localPort, sshKey, observer);
        }

        // 2. Fallback 1: serveo.net
        if (!established && active.get()) {
            established = runSingleProvider(localPort, "serveo.net", 22, "80:127.0.0.1:" + localPort, null, observer);
        }

        // 3. Fallback 2: localhost.run
        if (!established && active.get()) {
            established = runSingleProvider(localPort, "nokey@localhost.run", 22, "80:127.0.0.1:" + localPort, null, observer);
        }

        if (!active.get()) {
            if (observer != null) {
                observer.onTunnelStopped();
            }
            return;
        }

        if (active.getAndSet(false)) {
            this.currentDomain = "";
            this.currentHttpsUrl = "";
            if (observer != null) {
                observer.onTunnelError(established
                        ? "Kênh xuyên mạng đã ngắt kết nối (kiểm tra mạng Internet)"
                        : "Không thể mở kênh xuyên mạng (vui lòng kiểm tra kết nối Internet)");
            }
        }
    }

    private static Path ensureLocalTunnelKey() {
        try {
            Path dir = Path.of(System.getProperty("user.home", "."), ".deskanywhere");
            Files.createDirectories(dir);
            Path keyFile = dir.resolve("tunnel_ed25519");
            if (Files.isRegularFile(keyFile)) {
                return keyFile;
            }
            Process gen = new ProcessBuilder(
                    "ssh-keygen", "-t", "ed25519", "-N", "", "-f", keyFile.toAbsolutePath().toString(), "-q"
            ).redirectErrorStream(true).start();
            gen.waitFor(6, TimeUnit.SECONDS);
            if (Files.isRegularFile(keyFile)) {
                return keyFile;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean runSingleProvider(
            int localPort,
            String sshTarget,
            int sshPort,
            String forwardSpec,
            Path identityKey,
            TunnelObserver observer) {
        String nullKnownHosts = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? "NUL"
                : "/dev/null";

        List<String> cmd = new ArrayList<>();
        cmd.add("ssh");
        cmd.add("-4");
        cmd.add("-p");
        cmd.add(String.valueOf(sshPort));
        if (identityKey != null) {
            cmd.add("-i");
            cmd.add(identityKey.toAbsolutePath().toString());
            cmd.add("-o");
            cmd.add("BatchMode=yes");
        }
        cmd.add("-o");
        cmd.add("StrictHostKeyChecking=no");
        cmd.add("-o");
        cmd.add("UserKnownHostsFile=" + nullKnownHosts);
        cmd.add("-o");
        cmd.add("Compression=no");
        cmd.add("-o");
        cmd.add("IPQoS=lowdelay");
        cmd.add("-o");
        cmd.add("ConnectTimeout=8");
        cmd.add("-o");
        cmd.add("ServerAliveInterval=20");
        cmd.add("-o");
        cmd.add("ServerAliveCountMax=3");
        cmd.add("-o");
        cmd.add("ExitOnForwardFailure=yes");
        cmd.add("-T");
        if (forwardSpec.startsWith("-R")) {
            cmd.add(forwardSpec);
        } else {
            cmd.add("-R");
            cmd.add(forwardSpec);
        }
        cmd.add(sshTarget);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);

        boolean gotDomain = false;
        try {
            Process proc = pb.start();
            this.sshProcess = proc;

            try (InputStream in = proc.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String rawLine;
                while (active.get() && (rawLine = reader.readLine()) != null) {
                    String cleanLine = ANSI_ESCAPE.matcher(rawLine).replaceAll("");
                    Matcher m = PUBLIC_URL_PATTERN.matcher(cleanLine);
                    if (m.find()) {
                        String domain = m.group(1);
                        String url = "https://" + domain;
                        // Keep the first announced HTTPS domain for this tunnel session so QR does not flicker
                        if (!gotDomain) {
                            gotDomain = true;
                            this.currentDomain = domain;
                            this.currentHttpsUrl = url;
                            if (observer != null) {
                                observer.onTunnelActive(domain, url);
                            }
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return gotDomain;
    }
}
