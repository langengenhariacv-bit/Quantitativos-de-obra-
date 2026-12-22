package br.lang.controletv;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Procura TVs na rede Wi-Fi e descobre de que sistema é cada uma (LG, Samsung, Roku ou Google TV). */
final class TvFinder {

    static final class Found {
        final String ip;
        final String brand;
        final String name;

        Found(String ip, String brand, String name) {
            this.ip = ip;
            this.brand = brand;
            this.name = name;
        }
    }

    interface Callback {
        void onFound(List<Found> tvs);
    }

    private static final String SSDP_HOST = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String[] SEARCH_TARGETS = {
            "urn:lge-com:service:webos-second-screen:1",
            "urn:samsung.com:device:RemoteControlReceiver:1",
            "roku:ecp",
            "urn:dial-multiscreen-org:service:dial:1",
    };
    private static final String GOOGLE_SERVICE = "_androidtvremote2._tcp.";
    private static final int LISTEN_MS = 3500;
    private static final Pattern LOCATION = Pattern.compile("(?im)^location:\\s*(\\S+)");
    private static final Pattern FRIENDLY_NAME = Pattern.compile("<friendlyName>([^<]*)</friendlyName>");
    private static final Pattern ROKU_NAME = Pattern.compile("<(?:user-device-name|friendly-device-name)>([^<]+)<");
    private static final Pattern SAMSUNG_NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");

    private final Context context;

    TvFinder(Context context) {
        this.context = context.getApplicationContext();
    }

    void search(Callback callback) {
        new Thread(() -> callback.onFound(searchBlocking()), "tv-finder").start();
    }

    private List<Found> searchBlocking() {
        // IP -> resposta SSDP; no caso do Google TV, vazia.
        Map<String, String> replies = new ConcurrentHashMap<>();
        Map<String, String> names = new ConcurrentHashMap<>();
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("controle-tv");
        if (lock != null) {
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        Runnable stopGoogle = searchGoogle(replies, names);
        try {
            searchSsdp(replies);
        } finally {
            stopGoogle.run();
            if (lock != null) {
                lock.release();
            }
        }
        List<Found> found = identify(new ArrayList<>(replies.keySet()), replies, names);
        if (found.isEmpty() && wifi != null) {
            // Alguns roteadores bloqueiam a busca; confere os endereços da rede um a um.
            found = identify(neighbours(wifi), replies, names);
        }
        return found;
    }

    private static void searchSsdp(Map<String, String> replies) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(500);
            InetAddress group = InetAddress.getByName(SSDP_HOST);
            for (int round = 0; round < 2; round++) {
                for (String target : SEARCH_TARGETS) {
                    byte[] query = ("M-SEARCH * HTTP/1.1\r\n"
                            + "HOST: " + SSDP_HOST + ":" + SSDP_PORT + "\r\n"
                            + "MAN: \"ssdp:discover\"\r\n"
                            + "MX: 2\r\n"
                            + "ST: " + target + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                    socket.send(new DatagramPacket(query, query.length, group, SSDP_PORT));
                }
            }
            long end = System.currentTimeMillis() + LISTEN_MS;
            byte[] buffer = new byte[2048];
            while (System.currentTimeMillis() < end) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                String reply = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                String ip = packet.getAddress().getHostAddress();
                String before = replies.get(ip);
                replies.put(ip, before == null ? reply : before + "\r\n" + reply);
            }
        } catch (IOException e) {
            // Sem Wi-Fi ou rede bloqueando multicast: segue com o que encontrou.
        }
    }

    /** Google TV e Android TV se anunciam por mDNS. Devolve como parar a busca. */
    private Runnable searchGoogle(Map<String, String> replies, Map<String, String> names) {
        final NsdManager nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            return () -> { };
        }
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onServiceFound(NsdServiceInfo service) {
                try {
                    nsd.resolveService(service, new NsdManager.ResolveListener() {
                        @Override
                        public void onServiceResolved(NsdServiceInfo info) {
                            if (info.getHost() != null && !info.getHost().getHostAddress().contains(":")) {
                                String ip = info.getHost().getHostAddress();
                                replies.putIfAbsent(ip, "");
                                names.put(ip, info.getServiceName());
                            }
                        }

                        @Override
                        public void onResolveFailed(NsdServiceInfo info, int error) {
                            // A TV ainda pode aparecer pelo SSDP.
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Uma resolução por vez em Androids antigos.
                }
            }

            @Override
            public void onDiscoveryStarted(String type) {
            }

            @Override
            public void onDiscoveryStopped(String type) {
            }

            @Override
            public void onServiceLost(NsdServiceInfo service) {
            }

            @Override
            public void onStartDiscoveryFailed(String type, int error) {
            }

            @Override
            public void onStopDiscoveryFailed(String type, int error) {
            }
        };
        try {
            nsd.discoverServices(GOOGLE_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (RuntimeException e) {
            return () -> { };
        }
        return () -> {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (RuntimeException ignored) {
                // A busca nem chegou a começar.
            }
        };
    }

    private static List<String> neighbours(WifiManager wifi) {
        List<String> ips = new ArrayList<>();
        int own = wifi.getDhcpInfo() == null ? 0 : wifi.getDhcpInfo().ipAddress; // menor byte primeiro
        if (own == 0) {
            return ips;
        }
        String prefix = (own & 0xFF) + "." + (own >> 8 & 0xFF) + "." + (own >> 16 & 0xFF) + ".";
        for (int i = 1; i < 255; i++) {
            if (i != (own >> 24 & 0xFF)) {
                ips.add(prefix + i);
            }
        }
        return ips;
    }

    private static List<Found> identify(List<String> ips, Map<String, String> replies, Map<String, String> names) {
        Map<String, Found> found = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(48, ips.size())));
        for (String ip : ips) {
            pool.execute(() -> {
                Found tv = identify(ip, replies.getOrDefault(ip, ""), names.get(ip), 700);
                if (tv != null) {
                    found.put(ip, tv);
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(25, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Map<String, Found> ordered = new LinkedHashMap<>();
        for (String ip : ips) {
            if (found.containsKey(ip)) {
                ordered.put(ip, found.get(ip));
            }
        }
        return new ArrayList<>(ordered.values());
    }

    /** Descobre o sistema da TV em um endereço digitado; sem resposta, devolve o que já estava em uso. */
    static String brandOf(String ip, String current) {
        Found tv = identify(ip, "", null, 1500);
        return tv == null ? current : tv.brand;
    }

    private static Found identify(String ip, String reply, String googleName, int timeoutMs) {
        String lower = reply.toLowerCase(Locale.ROOT);
        if (lower.contains("webos") || lower.contains("lge") || lower.contains("lg electronics")) {
            return new Found(ip, "lg", or(friendlyName(reply), "TV LG"));
        }
        if (googleName != null || open(ip, 6466, timeoutMs)) {
            return new Found(ip, "google", or(or(googleName, friendlyName(reply)), "Google TV"));
        }
        if (open(ip, 8060, timeoutMs)) {
            String info = Http.call("GET", "http://" + ip + ":8060/query/device-info", 2000).body;
            if (info.contains("<device-info")) {
                return new Found(ip, "roku", or(first(ROKU_NAME, info), "TV Roku"));
            }
        }
        if (open(ip, 8001, timeoutMs)) {
            String info = Http.call("GET", "http://" + ip + ":8001/api/v2/", 2000).body;
            if (info.toLowerCase(Locale.ROOT).contains("samsung")) {
                return new Found(ip, "samsung", or(first(SAMSUNG_NAME, info), "TV Samsung"));
            }
        }
        if (open(ip, 3001, timeoutMs) || open(ip, 3000, timeoutMs)) {
            return new Found(ip, "lg", "TV LG");
        }
        return null;
    }

    private static boolean open(String ip, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String friendlyName(String reply) {
        String location = first(LOCATION, reply);
        return location == null ? null : first(FRIENDLY_NAME, Http.call("GET", location, 2000).body);
    }

    private static String first(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String or(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }
}
