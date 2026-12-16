package com.baconbao.relay;

import com.baconbao.common.util.AppConfig;
import com.baconbao.relay.db.DatabaseSchemaInitializer;
import com.baconbao.relay.db.HostRepository;
import com.baconbao.relay.db.SessionAuditRepository;
import com.baconbao.relay.db.SqlServerManager;
import com.baconbao.relay.db.UserRepository;
import com.baconbao.relay.session.HostRegistry;
import com.baconbao.relay.session.SessionRouter;
import com.baconbao.relay.transport.TcpRelayHandler;
import com.baconbao.relay.transport.UdpRelayForwarder;
import com.baconbao.relay.web.EmbeddedHttpGateway;
import com.baconbao.relay.web.WebSocketBridgeServer;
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
    private final int requestedHttpPort;
    private final int requestedWsPort;
    private final AppConfig appConfig;
    private final HostRegistry hostRegistry = new HostRegistry();
    private final SessionRouter sessionRouter = new SessionRouter();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket tcpServerSocket;
    private UdpRelayForwarder udpForwarder;
    private EmbeddedHttpGateway httpGateway;
    private WebSocketBridgeServer wsBridgeServer;
    private SqlServerManager sqlServerManager;
    private UserRepository userRepository;
    private HostRepository hostRepository;
    private SessionAuditRepository sessionAuditRepository;
    private ExecutorService clientPool;
    private Thread acceptThread;

    public RelayServerMain(int tcpPort, int udpPort) {
        this(tcpPort, udpPort, -1, -1);
    }

    public RelayServerMain(int tcpPort, int udpPort, int httpPort, int wsPort) {
        this(tcpPort, udpPort, httpPort, wsPort, null);
    }

    public RelayServerMain(int tcpPort, int udpPort, int httpPort, int wsPort, AppConfig appConfig) {
        this.requestedTcpPort = tcpPort;
        this.requestedUdpPort = udpPort;
        this.requestedHttpPort = httpPort;
        this.requestedWsPort = wsPort;
        this.appConfig = appConfig;
    }

    public int getTcpPort() {
        return tcpServerSocket != null ? tcpServerSocket.getLocalPort() : requestedTcpPort;
    }

    public int getUdpPort() {
        return udpForwarder != null ? udpForwarder.getLocalPort() : requestedUdpPort;
    }

    public int getHttpPort() {
        return httpGateway != null ? httpGateway.getPort() : requestedHttpPort;
    }

    public int getWsPort() {
        return wsBridgeServer != null ? wsBridgeServer.getPort() : requestedWsPort;
    }

    public HostRegistry getHostRegistry() {
        return hostRegistry;
    }

    public SessionRouter getSessionRouter() {
        return sessionRouter;
    }

    public SqlServerManager getSqlServerManager() {
        return sqlServerManager;
    }

    public boolean isRunning() {
        return running.get();
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }

        AppConfig dbConfig = (appConfig != null)
                ? appConfig
                : new AppConfig(
                        AppConfig.DEFAULT_RELAY_HOST,
                        requestedTcpPort,
                        requestedUdpPort,
                        AppConfig.DEFAULT_LAN_DISCOVERY_PORT,
                        requestedHttpPort,
                        requestedWsPort);
        this.sqlServerManager = new SqlServerManager(dbConfig);
        if (this.sqlServerManager.isAvailable()) {
            new DatabaseSchemaInitializer(this.sqlServerManager).initialize();
        }
        this.userRepository = new UserRepository(this.sqlServerManager);
        this.hostRepository = new HostRepository(this.sqlServerManager);
        this.sessionAuditRepository = new SessionAuditRepository(this.sqlServerManager);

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

        if (requestedWsPort >= 0) {
            wsBridgeServer = new WebSocketBridgeServer(
                    requestedWsPort, this::getTcpPort, this::getUdpPort);
            wsBridgeServer.start();
        }
        if (requestedHttpPort >= 0) {
            int resolvedWsPort = (wsBridgeServer != null && wsBridgeServer.getPort() > 0)
                    ? wsBridgeServer.getPort()
                    : requestedWsPort;
            httpGateway = new EmbeddedHttpGateway(requestedHttpPort, resolvedWsPort);
            httpGateway.start();
        }

        acceptThread = new Thread(this::acceptLoop, "BaconBao-Relay-Accept");
        acceptThread.setDaemon(false);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (httpGateway != null) {
            httpGateway.stop();
            httpGateway = null;
        }
        if (wsBridgeServer != null) {
            wsBridgeServer.shutdownAll();
            wsBridgeServer = null;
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
        if (sqlServerManager != null) {
            sqlServerManager.shutdown();
            sqlServerManager = null;
        }
        userRepository = null;
        hostRepository = null;
        sessionAuditRepository = null;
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
                    pool.execute(new TcpRelayHandler(
                            client,
                            hostRegistry,
                            sessionRouter,
                            userRepository,
                            hostRepository,
                            sessionAuditRepository));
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
        int httpPort = config.getRelayHttpPort();
        int wsPort = config.getRelayWsPort();

        if (args.length >= 1) {
            tcpPort = Integer.parseInt(args[0]);
        }
        if (args.length >= 2) {
            udpPort = Integer.parseInt(args[1]);
        }
        if (args.length >= 3) {
            httpPort = Integer.parseInt(args[2]);
        }
        if (args.length >= 4) {
            wsPort = Integer.parseInt(args[3]);
        }

        RelayServerMain server = new RelayServerMain(tcpPort, udpPort, httpPort, wsPort, config);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "BaconBao-Relay-Shutdown"));
        server.start();

        System.out.println("====================================================");
        System.out.println(" BaconBao Public Relay Server is RUNNING");
        System.out.println(" TCP Signaling/Relay Port : " + server.getTcpPort());
        System.out.println(" UDP Streaming/Punch Port : " + server.getUdpPort());
        System.out.println(" HTTP Web Gateway Port    : " + server.getHttpPort());
        System.out.println(" WebSocket Bridge Port    : " + server.getWsPort());
        System.out.println(" SQL Server DB Status     : "
                + (server.getSqlServerManager() != null && server.getSqlServerManager().isAvailable()
                        ? "ONLINE"
                        : "FALLBACK (CSV ONLY)"));
        System.out.println("====================================================");
    }
}
