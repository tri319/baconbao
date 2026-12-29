package com.dieukhientuxa.mang;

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
public final class DichVuXuyenMang {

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

    private volatile AtomicBoolean activeRunFlag = new AtomicBoolean(false);
    private volatile Process sshProcess;
    private volatile String currentDomain = "";
    private volatile String currentHttpsUrl = "";

    public DichVuXuyenMang() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "DieuKhienTuXa-Tunnel-Cleanup"));
    }

    public boolean isActive() {
        return activeRunFlag.get() && sshProcess != null && sshProcess.isAlive();
    }

    public String getCurrentDomain() {
        return currentDomain;
    }

    public String getCurrentHttpsUrl() {
        return currentHttpsUrl;
    }

    public synchronized void startAsync(int localPort, TunnelObserver observer) {
        stop();
        AtomicBoolean runFlag = new AtomicBoolean(true);
        this.activeRunFlag = runFlag;
        if (observer != null) {
            observer.onTunnelStarting();
        }

        Thread launcher = new Thread(() -> runTunnelWithFallback(localPort, runFlag, observer), "DieuKhienTuXa-InternetTunnel");
        launcher.setDaemon(true);
        launcher.start();
    }

    public synchronized void stop() {
        activeRunFlag.set(false);
        currentDomain = "";
        currentHttpsUrl = "";
        Process proc = this.sshProcess;
        this.sshProcess = null;
        if (proc != null) {
            proc.destroyForcibly();
        }
    }

    private void runTunnelWithFallback(int localPort, AtomicBoolean runFlag, TunnelObserver observer) {
        boolean established = false;

        // 1. Primary: High-bandwidth Asia-Pacific tunnel over port 443 (a.pinggy.io)
        Path sshKey = ensureLocalTunnelKey();
        if (sshKey != null && runFlag.get()) {
            established = runSingleProvider(localPort, "a.pinggy.io", 443, "-R0:127.0.0.1:" + localPort, sshKey, runFlag, observer);
        }

        // 2. Fallback 1: serveo.net
        if (!established && runFlag.get()) {
            established = runSingleProvider(localPort, "serveo.net", 22, "80:127.0.0.1:" + localPort, null, runFlag, observer);
        }

        // 3. Fallback 2: localhost.run
        if (!established && runFlag.get()) {
            established = runSingleProvider(localPort, "nokey@localhost.run", 22, "80:127.0.0.1:" + localPort, null, runFlag, observer);
        }

        if (!runFlag.get()) {
            // Only notify onTunnelStopped if this run was explicitly stopped (not superseded by a newer startAsync)
            if (observer != null && this.activeRunFlag == runFlag) {
                observer.onTunnelStopped();
            }
            return;
        }

        if (runFlag.getAndSet(false)) {
            if (this.activeRunFlag == runFlag) {
                this.currentDomain = "";
                this.currentHttpsUrl = "";
                if (observer != null) {
                    observer.onTunnelError(established
                            ? "Kênh xuyên mạng đã ngắt kết nối (kiểm tra mạng Internet)"
                            : "Không thể mở kênh xuyên mạng (vui lòng kiểm tra kết nối Internet)");
                }
            }
        }
    }

    private static Path ensureLocalTunnelKey() {
        Process gen = null;
        try {
            Path dir = Path.of(System.getProperty("user.home", "."), ".dieukhientuxa");
            Files.createDirectories(dir);
            Path keyFile = dir.resolve("tunnel_ed25519");
            if (Files.isRegularFile(keyFile)) {
                return keyFile;
            }
            gen = new ProcessBuilder(
                    "ssh-keygen", "-t", "ed25519", "-N", "", "-f", keyFile.toAbsolutePath().toString(), "-q"
            ).redirectErrorStream(true).start();
            if (!gen.waitFor(6, TimeUnit.SECONDS)) {
                gen.destroyForcibly();
            }
            if (Files.isRegularFile(keyFile)) {
                return keyFile;
            }
        } catch (Exception ignored) {
            if (gen != null) {
                gen.destroyForcibly();
            }
        }
        return null;
    }

    private boolean runSingleProvider(
            int localPort,
            String sshTarget,
            int sshPort,
            String forwardSpec,
            Path identityKey,
            AtomicBoolean runFlag,
            TunnelObserver observer) {
        String nullKnownHosts = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")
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
        }
        cmd.add("-o");
        cmd.add("BatchMode=yes");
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

        AtomicBoolean gotDomain = new AtomicBoolean(false);
        Process proc = null;
        Thread watchdog = null;
        try {
            if (!runFlag.get()) {
                return false;
            }
            proc = pb.start();
            synchronized (this) {
                if (!runFlag.get()) {
                    proc.destroyForcibly();
                    return false;
                }
                this.sshProcess = proc;
            }

            final Process activeProc = proc;
            watchdog = new Thread(() -> {
                try {
                    Thread.sleep(15_000L);
                    if (!gotDomain.get() && activeProc.isAlive()) {
                        activeProc.destroyForcibly();
                    }
                } catch (InterruptedException ignoredInt) {
                }
            }, "DieuKhienTuXa-Tunnel-Watchdog");
            watchdog.setDaemon(true);
            watchdog.start();

            try (InputStream in = proc.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String rawLine;
                while (runFlag.get() && (rawLine = reader.readLine()) != null) {
                    String cleanLine = ANSI_ESCAPE.matcher(rawLine).replaceAll("");
                    Matcher m = PUBLIC_URL_PATTERN.matcher(cleanLine);
                    if (m.find()) {
                        String domain = m.group(1);
                        String url = "https://" + domain;
                        // Keep the first announced HTTPS domain for this tunnel session so QR does not flicker
                        if (gotDomain.compareAndSet(false, true)) {
                            this.currentDomain = domain;
                            this.currentHttpsUrl = url;
                            if (observer != null && runFlag.get()) {
                                observer.onTunnelActive(domain, url);
                            }
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (watchdog != null) {
                watchdog.interrupt();
            }
            if (proc != null) {
                proc.destroyForcibly();
                synchronized (this) {
                    if (this.sshProcess == proc) {
                        this.sshProcess = null;
                    }
                }
            }
        }
        return gotDomain.get();
    }
}
