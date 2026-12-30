package br.homelab.painelrtsp;

import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.security.SecureRandom;

/**
 * Proxy RTSP local (127.0.0.1) que faz a autenticação na câmera.
 *
 * O player nativo do Android 4.4 calcula o Digest com o realm fixo "Streaming Server",
 * então câmeras como as TP-Link/Tapo (realm "TP-LINK Streaming Media") sempre respondem 401.
 * Aqui o player conversa sem senha com o proxy, e o proxy repassa cada requisição à câmera
 * com o cabeçalho Authorization Digest correto. Os URLs nas respostas
 * (Content-Base, RTP-Info, SDP) são reescritos para apontar para o proxy.
 * RTP via UDP vai direto da câmera para o tablet; RTP intercalado no TCP passa pelo proxy.
 *
 * Segurança:
 *  - só Digest: autenticação Basic (senha praticamente em texto) é recusada, mesmo que a câmera
 *    (ou alguém se passando por ela na rede) ofereça só Basic;
 *  - a URL local tem um token aleatório: outros apps do aparelho não conseguem usar o proxy;
 *  - a câmera só é contatada depois que a conexão local apresenta o token, com prazo e limite de conexões;
 *  - limites de tamanho nas mensagens RTSP, para uma resposta maliciosa não derrubar o app.
 */
final class RtspProxy {
    private static final String TAG = "PainelRtspProxy";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_LINE = 8 * 1024;   // bytes por linha
    private static final int MAX_HEADERS = 64;      // cabeçalhos por mensagem
    private static final int MAX_BODY = 64 * 1024;  // corpo (SDP) por mensagem

    private static final int TOKEN_TIMEOUT_MS = 5000; // prazo total para o cliente local apresentar o token
    private static final int MAX_WAITING = 8;         // conexões locais ainda sem token validado

    private final AtomicInteger waiting = new AtomicInteger();
    private final String camHost;
    private final int camPort;
    private final String camPath;
    private final String user;
    private final String pass;
    private final String token = randomHex(16); // segredo da URL local (127.0.0.1)
    private ServerSocket server;
    private volatile boolean closed;

    // Desafio de autenticação compartilhado entre conexões (a câmera costuma reaproveitar o nonce).
    private volatile String authScheme;
    private volatile String realm;
    private volatile String nonce;
    private volatile String opaque;
    private volatile String qop;
    private volatile String algorithm;
    private int nc;

    private RtspProxy(String host, int port, String path, String user, String pass) {
        this.camHost = host;
        this.camPort = port;
        this.camPath = path;
        this.user = user;
        this.pass = pass;
    }

    /** Retorna um proxy se a URL tiver usuário/senha; caso contrário null (usa a URL direto). */
    static RtspProxy forUrl(String url) {
        if (url == null) return null;
        String lower = url.toLowerCase();
        if (!lower.startsWith("rtsp://")) return null;
        String rest = url.substring(7);
        int slash = rest.indexOf('/', Math.max(0, rest.lastIndexOf('@')));
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        String path = slash >= 0 ? rest.substring(slash) : "/";
        int at = authority.lastIndexOf('@');
        if (at < 0) return null;
        String userInfo = authority.substring(0, at);
        String hostPort = authority.substring(at + 1);
        int colon = userInfo.indexOf(':');
        String u = colon >= 0 ? userInfo.substring(0, colon) : userInfo;
        String p = colon >= 0 ? userInfo.substring(colon + 1) : "";
        String host = hostPort;
        int port = 554;
        int pc = hostPort.lastIndexOf(':');
        if (pc > 0 && hostPort.indexOf(']') < pc) {
            host = hostPort.substring(0, pc);
            try {
                port = Integer.parseInt(hostPort.substring(pc + 1));
            } catch (NumberFormatException ignored) {
            }
        }
        return new RtspProxy(host, port, path, decode(u), decode(p));
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String decode(String s) {
        if (s.indexOf('%') < 0) return s;
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Inicia o servidor local e devolve a URL (sem senha) que o player deve abrir. */
    synchronized String start() throws IOException {
        if (server == null) {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "rtsp-proxy-accept");
            t.setDaemon(true);
            t.start();
        }
        return localBase() + camPath;
    }

    void close() {
        closed = true;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
    }

    private String localBase() {
        return "rtsp://127.0.0.1:" + server.getLocalPort() + "/" + token;
    }

    private String camBase() {
        // Mantém sempre a porta, como o VLC: algumas câmeras (Tapo) validam o "uri" do Digest literalmente.
        return "rtsp://" + camHost + ":" + camPort;
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                final Socket client = server.accept();
                if (waiting.incrementAndGet() > MAX_WAITING) {
                    waiting.decrementAndGet();
                    Log.w(TAG, "conexões locais demais; recusada");
                    client.close();
                    continue;
                }
                Log.i(TAG, "accept ok");
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        new Session(client).run();
                    }
                }, "rtsp-proxy-session");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (closed) return;
                Log.w(TAG, "accept: " + e);
                SystemClock.sleep(200); // ex.: sem descritores livres; evita laço ocupando a CPU
            }
        }
    }

    /** Só aceita pedidos com o token da URL local. */
    private boolean hasToken(String startLine) {
        String[] p = startLine.split(" ", 3);
        return p.length == 3 && p[1].startsWith(localBase());
    }

    // ---------------------------------------------------------------- mensagens RTSP

    private static final class Message {
        String startLine;
        final List<String[]> headers = new ArrayList<String[]>();
        byte[] body = new byte[0];
        byte[] interleaved; // quadro '$' (RTP sobre TCP), repassado sem alteração

        String header(String name) {
            for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) return h[1];
            return null;
        }

        List<String> headerAll(String name) {
            List<String> out = new ArrayList<String>();
            for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) out.add(h[1]);
            return out;
        }

        void setHeader(String name, String value) {
            removeHeader(name);
            headers.add(new String[]{name, value});
        }

        void removeHeader(String name) {
            for (int i = headers.size() - 1; i >= 0; i--) {
                if (headers.get(i)[0].equalsIgnoreCase(name)) headers.remove(i);
            }
        }

        byte[] toBytes() throws IOException {
            if (interleaved != null) return interleaved;
            StringBuilder sb = new StringBuilder();
            sb.append(startLine).append("\r\n");
            boolean hasLen = false;
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase("Content-Length")) {
                    hasLen = true;
                    sb.append("Content-Length: ").append(body.length).append("\r\n");
                } else {
                    sb.append(h[0]).append(": ").append(h[1]).append("\r\n");
                }
            }
            if (!hasLen && body.length > 0) sb.append("Content-Length: ").append(body.length).append("\r\n");
            sb.append("\r\n");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(sb.toString().getBytes("ISO-8859-1"));
            out.write(body);
            return out.toByteArray();
        }
    }

    private static Message read(InputStream in) throws IOException {
        in.mark(1);
        int first = in.read();
        if (first < 0) return null;
        Message m = new Message();
        if (first == '$') {
            byte[] hdr = new byte[3];
            readFully(in, hdr);
            int len = ((hdr[1] & 0xff) << 8) | (hdr[2] & 0xff);
            byte[] frame = new byte[4 + len];
            frame[0] = '$';
            System.arraycopy(hdr, 0, frame, 1, 3);
            readFully(in, frame, 4, len);
            m.interleaved = frame;
            return m;
        }
        in.reset();
        String line;
        do {
            line = readLine(in);
            if (line == null) return null;
        } while (line.length() == 0);
        m.startLine = line;
        while ((line = readLine(in)) != null && line.length() > 0) {
            if (m.headers.size() >= MAX_HEADERS) throw new IOException("cabeçalhos demais");
            int c = line.indexOf(':');
            if (c > 0) m.headers.add(new String[]{line.substring(0, c).trim(), line.substring(c + 1).trim()});
        }
        String len = m.header("Content-Length");
        if (len != null) {
            int n;
            try {
                n = Integer.parseInt(len.trim());
            } catch (NumberFormatException e) {
                throw new IOException("Content-Length inválido");
            }
            if (n < 0 || n > MAX_BODY) throw new IOException("Content-Length fora do limite: " + n);
            m.body = new byte[n];
            readFully(in, m.body);
        }
        return m;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > MAX_LINE) throw new IOException("linha RTSP longa demais");
        }
        if (c < 0 && sb.length() == 0) return null;
        return sb.toString();
    }

    private static void readFully(InputStream in, byte[] b) throws IOException {
        readFully(in, b, 0, b.length);
    }

    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(b, off, len);
            if (n < 0) throw new IOException("EOF");
            off += n;
            len -= n;
        }
    }

    // ---------------------------------------------------------------- autenticação

    private void parseChallenge(Message resp) {
        for (String h : resp.headerAll("WWW-Authenticate")) {
            String lower = h.toLowerCase();
            if (lower.startsWith("digest")) {
                authScheme = "Digest";
                realm = attr(h, "realm");
                nonce = attr(h, "nonce");
                opaque = attr(h, "opaque");
                qop = attr(h, "qop");
                algorithm = attr(h, "algorithm");
                synchronized (this) {
                    nc = 0;
                }
                return;
            }
        }
        // Basic não é usado: enviaria a senha praticamente em texto pela rede.
        authScheme = null;
        Log.w(TAG, "câmera não ofereceu autenticação Digest; Basic é recusado por segurança");
    }

    private static String attr(String header, String name) {
        String lower = header.toLowerCase();
        int i = lower.indexOf(name.toLowerCase() + "=");
        while (i > 0 && Character.isLetterOrDigit(lower.charAt(i - 1))) {
            i = lower.indexOf(name.toLowerCase() + "=", i + 1);
        }
        if (i < 0) return null;
        int s = i + name.length() + 1;
        if (s < header.length() && header.charAt(s) == '"') {
            int e = header.indexOf('"', s + 1);
            return e > s ? header.substring(s + 1, e) : header.substring(s + 1);
        }
        int e = header.indexOf(',', s);
        return (e > s ? header.substring(s, e) : header.substring(s)).trim();
    }

    private void addAuth(Message req) {
        req.removeHeader("Authorization");
        if (!"Digest".equals(authScheme)) return;
        try {
            String[] parts = req.startLine.split(" ");
            String method = parts[0];
            String uri = parts.length > 1 ? parts[1] : "*";
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5(method + ":" + uri);
            StringBuilder sb = new StringBuilder();
            sb.append("Digest username=\"").append(user).append("\", realm=\"").append(realm)
                    .append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri).append("\"");
            String response;
            if (qop != null && qop.toLowerCase().contains("auth")) {
                String ncStr;
                synchronized (this) {
                    ncStr = String.format("%08x", ++nc);
                }
                String cnonce = randomHex(8);
                response = md5(ha1 + ":" + nonce + ":" + ncStr + ":" + cnonce + ":auth:" + ha2);
                sb.append(", qop=auth, nc=").append(ncStr).append(", cnonce=\"").append(cnonce).append("\"");
            } else {
                response = md5(ha1 + ":" + nonce + ":" + ha2);
            }
            sb.append(", response=\"").append(response).append("\"");
            if (opaque != null) sb.append(", opaque=\"").append(opaque).append("\"");
            if (algorithm != null) sb.append(", algorithm=").append(algorithm);
            req.setHeader("Authorization", sb.toString());
        } catch (Exception e) {
            Log.w(TAG, "auth: " + e);
        }
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    // ---------------------------------------------------------------- reescrita de URLs

    private String toCamera(String s) {
        return s == null ? null : s.replace(localBase(), camBase());
    }

    private String toLocal(String s) {
        if (s == null) return null;
        String out = s;
        out = out.replace("rtsp://" + camHost + ":" + camPort, localBase());
        out = out.replace("rtsp://" + camHost, localBase());
        // URLs que ainda trazem usuário/senha
        out = out.replaceAll("rtsp://[^/@\\s\"]+@" + java.util.regex.Pattern.quote(camHost) + "(:\\d+)?",
                java.util.regex.Matcher.quoteReplacement(localBase()));
        return out;
    }

    // ---------------------------------------------------------------- sessão

    private final class Session {
        private final Socket client;
        private Socket cam;
        private OutputStream camOut;
        private final Map<String, Message> pending = new HashMap<String, Message>();

        Session(Socket client) {
            this.client = client;
        }

        void run() {
            try {
                client.setTcpNoDelay(true);
                InputStream clientIn = new BufferedInputStream(client.getInputStream(), 16384);
                boolean ok;
                try {
                    ok = hasToken(peekFirstLine(clientIn));
                } finally {
                    waiting.decrementAndGet();
                }
                if (!ok) {
                    refuse();
                    return;
                }
                Log.i(TAG, "player conectou; abrindo câmera " + camHost + ":" + camPort);
                cam = new Socket();
                cam.connect(new InetSocketAddress(camHost, camPort), 8000);
                Log.i(TAG, "câmera conectada");
                cam.setTcpNoDelay(true);
                camOut = cam.getOutputStream();
                final InputStream camIn = new BufferedInputStream(cam.getInputStream(), 65536);
                final OutputStream clientOut = client.getOutputStream();

                Thread down = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            cameraToClient(camIn, clientOut);
                        } catch (Throwable e) {
                            Log.w(TAG, "câmera->player: " + e, e);
                        } finally {
                            closeAll();
                        }
                    }
                }, "rtsp-proxy-down");
                down.setDaemon(true);
                down.start();

                clientToCamera(clientIn);
            } catch (Throwable e) {
                Log.w(TAG, "sessão: " + e, e);
            } finally {
                closeAll();
            }
        }

        /** Lê a primeira linha sem consumi-la, com prazo total de TOKEN_TIMEOUT_MS. */
        private String peekFirstLine(InputStream in) throws IOException {
            long deadline = SystemClock.elapsedRealtime() + TOKEN_TIMEOUT_MS;
            in.mark(MAX_LINE + 1);
            StringBuilder sb = new StringBuilder();
            while (true) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) throw new IOException("cliente local não apresentou o token a tempo");
                client.setSoTimeout((int) left);
                int c = in.read();
                if (c < 0 || c == '\n') break;
                if (c != '\r') sb.append((char) c);
                if (sb.length() >= MAX_LINE) throw new IOException("linha RTSP longa demais");
            }
            in.reset();
            client.setSoTimeout(0);
            return sb.toString();
        }

        private void refuse() throws IOException {
            Log.w(TAG, "pedido local sem o token do proxy; conexão recusada");
            OutputStream o = client.getOutputStream();
            o.write("RTSP/1.0 403 Forbidden\r\nContent-Length: 0\r\n\r\n".getBytes("ISO-8859-1"));
            o.flush();
        }

        private void clientToCamera(InputStream in) throws IOException {
            Message m;
            while ((m = read(in)) != null) {
                if (m.interleaved == null) {
                    if (!hasToken(m.startLine)) {
                        refuse();
                        return;
                    }
                    String[] p = m.startLine.split(" ", 3);
                    m.startLine = p[0] + " " + toCamera(p[1]) + " " + p[2];
                    String cseq = m.header("CSeq");
                    if (cseq != null) {
                        synchronized (pending) {
                            pending.put(cseq.trim(), m);
                        }
                    }
                    addAuth(m);
                    Log.i(TAG, "-> " + m.startLine.replaceFirst(" rtsp://[^ ]+", " <url>"));
                }
                sendToCamera(m);
            }
        }

        private void cameraToClient(InputStream in, OutputStream out) throws IOException {
            Message m;
            while ((m = read(in)) != null) {
                if (m.interleaved != null) {
                    out.write(m.interleaved);
                    continue;
                }
                Log.i(TAG, "<- " + m.startLine);
                String cseq = m.header("CSeq");
                Message req = null;
                if (cseq != null) {
                    synchronized (pending) {
                        req = pending.remove(cseq.trim());
                    }
                }
                if (m.startLine.contains(" 401 ") && req != null
                        && req.header("X-Proxy-Retried") == null && !m.headerAll("WWW-Authenticate").isEmpty()) {
                    // Refaz a requisição com a autenticação correta; o player nem vê o 401.
                    parseChallenge(m);
                    if (authScheme == null) {
                        // Só Basic oferecido: não envia a senha; o 401 segue para o player.
                        m.removeHeader("WWW-Authenticate");
                        out.write(m.toBytes());
                        out.flush();
                        continue;
                    }
                    req.setHeader("X-Proxy-Retried", "1");
                    addAuth(req);
                    synchronized (pending) {
                        pending.put(cseq.trim(), req);
                    }
                    Message send = copyWithoutMarker(req);
                    sendToCamera(send);
                    continue;
                }
                if (m.startLine.contains(" 401 ")) {
                    Log.w(TAG, "câmera recusou usuário/senha (401)");
                }
                m.removeHeader("WWW-Authenticate");
                for (String[] h : m.headers) {
                    if (h[0].equalsIgnoreCase("Content-Base") || h[0].equalsIgnoreCase("Content-Location")
                            || h[0].equalsIgnoreCase("RTP-Info") || h[0].equalsIgnoreCase("Location")) {
                        h[1] = toLocal(h[1]);
                    }
                }
                if (m.body.length > 0) {
                    m.body = toLocal(new String(m.body, "ISO-8859-1")).getBytes("ISO-8859-1");
                }
                out.write(m.toBytes());
                out.flush();
            }
        }

        private Message copyWithoutMarker(Message req) {
            Message c = new Message();
            c.startLine = req.startLine;
            for (String[] h : req.headers) {
                if (!h[0].equalsIgnoreCase("X-Proxy-Retried")) c.headers.add(new String[]{h[0], h[1]});
            }
            c.body = req.body;
            return c;
        }

        private void sendToCamera(Message m) throws IOException {
            Message out = m;
            if (m.interleaved == null && m.header("X-Proxy-Retried") != null) out = copyWithoutMarker(m);
            byte[] b = out.toBytes();
            synchronized (this) {
                camOut.write(b);
                camOut.flush();
            }
        }

        private void closeAll() {
            try {
                client.close();
            } catch (IOException ignored) {
            }
            try {
                if (cam != null) cam.close();
            } catch (IOException ignored) {
            }
        }
    }
}
