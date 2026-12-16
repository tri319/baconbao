package com.baconbao.relay;

import com.baconbao.common.util.AppConfig;
import com.baconbao.relay.session.HostRegistry;
import com.baconbao.relay.session.SessionRouter;
import com.baconbao.relay.transport.TcpRelayHandler;
import com.baconbao.relay.transport.UdpRelayForwarder;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone Public Signaling & Relay Server.
 * Defaults to TCP port 9000 and UDP port 9001 (configurable via {@code netpulse.properties} or CLI args).
 */
public class RelayServerMain {

    private final int requestedTcpPort;
    private final int requestedUdpPort;
    private final HostRegistry hostRegistry = new HostRegistry();
    private final SessionRouter sessionRouter = new SessionRouter();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket tcpServerSocket;
    private UdpRelayForwarder udpForwarder;
    private ExecutorService clientPool;
    private Thread acceptThread;

    public RelayServerMain(int tcpPort, int udpPort) {
        this.requestedTcpPort = tcpPort;
        this.requestedUdpPort = udpPort;
    }

    public int getTcpPort() {
        return tcpServerSocket != null ? tcpServerSocket.getLocalPort() : requestedTcpPort;
    }

    public int getUdpPort() {
        return udpForwarder != null ? udpForwarder.getLocalPort() : requestedUdpPort;
    }

    public HostRegistry getHostRegistry() {
        return hostRegistry;
    }

    public SessionRouter getSessionRouter() {
        return sessionRouter;
    }

    public boolean isRunning() {
        return running.get();
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }

        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(requestedTcpPort));

        UdpRelayForwarder forwarder = new UdpRelayForwarder(requestedUdpPort, sessionRouter);

        this.tcpServerSocket = ss;
        this.udpForwarder = forwarder;
        this.clientPool = Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "BaconBao-Relay-TCP");
            t.setDaemon(true);
            return t;
        });
        this.running.set(true);

        forwarder.start();
        acceptThread = new Thread(this::acceptLoop, "BaconBao-Relay-Accept");
        acceptThread.setDaemon(false);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (udpForwarder != null) {
            udpForwarder.stop();
            udpForwarder = null;
        }
        if (tcpServerSocket != null) {
            try {
                tcpServerSocket.close();
            } catch (IOException ignored) {
            }
            tcpServerSocket = null;
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
            clientPool = null;
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.tcpServerSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                ExecutorService pool = this.clientPool;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(new TcpRelayHandler(client, hostRegistry, sessionRouter));
                } else {
                    client.close();
                }
            } catch (IOException ex) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    public static void main(String[] args) throws IOException {
        AppConfig config = AppConfig.load();
        int tcpPort = config.getRelayTcpPort();
        int udpPort = config.getRelayUdpPort();

        if (args.length >= 1) {
            tcpPort = Integer.parseInt(args[0]);
        }
        if (args.length >= 2) {
            udpPort = Integer.parseInt(args[1]);
        }

        RelayServerMain server = new RelayServerMain(tcpPort, udpPort);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "BaconBao-Relay-Shutdown"));
        server.start();

        System.out.println("====================================================");
        System.out.println(" BaconBao Public Relay Server is RUNNING");
        System.out.println(" TCP Signaling/Relay Port : " + server.getTcpPort());
        System.out.println(" UDP Streaming/Punch Port : " + server.getUdpPort());
        System.out.println("====================================================");
    }
}
