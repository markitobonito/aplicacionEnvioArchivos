package com.example.myapplication;

import android.util.Base64;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class TailscaleClient {

    private final OkHttpClient http = new OkHttpClient();

    /**
     * Fetch online peer IPs from Tailscale API for the given tailnet using the provided apiKey.
     * Returns list of IP strings (may include multiple addresses per device).
     */
    public List<String> fetchPeers(String apiKey, String tailnet) throws Exception {
        List<String> ips = new ArrayList<>();
        if (apiKey == null || apiKey.isEmpty()) throw new IllegalArgumentException("apiKey required");
        if (tailnet == null || tailnet.isEmpty()) throw new IllegalArgumentException("tailnet required");

        String url = String.format("https://api.tailscale.com/api/v2/tailnet/%s/devices", tailnet);
        String credential = Base64.encodeToString((apiKey + ":").getBytes("UTF-8"), Base64.NO_WRAP);

        Request req = new Request.Builder()
                .url(url)
                .header("Authorization", "Basic " + credential)
                .get()
                .build();

        try (Response resp = http.newCall(req).execute()) {
            if (!resp.isSuccessful()) throw new Exception("Tailscale API error: " + resp.code());
            String body = resp.body().string();
            JSONObject root = new JSONObject(body);

            // Common response: { "devices": [ { "name":..., "addresses": [...], "online": true }, ... ] }
            if (root.has("devices")) {
                JSONArray devices = root.getJSONArray("devices");
                for (int i = 0; i < devices.length(); i++) {
                    JSONObject d = devices.getJSONObject(i);
                    boolean online = d.optBoolean("online", true);
                    if (!online) continue;
                    // addresses might be in different fields
                    if (d.has("addresses")) {
                        JSONArray addrs = d.getJSONArray("addresses");
                        for (int j = 0; j < addrs.length(); j++) {
                            String a = addrs.getString(j);
                            ips.add(a);
                        }
                    } else if (d.has("TailscaleIPs")) {
                        JSONArray addrs = d.getJSONArray("TailscaleIPs");
                        for (int j = 0; j < addrs.length(); j++) {
                            ips.add(addrs.getString(j));
                        }
                    }
                }
            } else if (root.has("Peer") || root.has("Self")) {
                // Fallback for 'tailscale status --json' style responses
                if (root.has("Self")) {
                    JSONObject self = root.getJSONObject("Self");
                    if (self.has("TailscaleIPs")) {
                        JSONArray addrs = self.getJSONArray("TailscaleIPs");
                        for (int i = 0; i < addrs.length(); i++) ips.add(addrs.getString(i));
                    }
                }
                if (root.has("Peer")) {
                    JSONObject peers = root.getJSONObject("Peer");
                    JSONArray names = peers.names();
                    if (names != null) {
                        for (int ni = 0; ni < names.length(); ni++) {
                            String key = names.getString(ni);
                            JSONObject p = peers.getJSONObject(key);
                            if (p.optBoolean("Online", false)) {
                                JSONArray addrs = p.optJSONArray("TailscaleIPs");
                                if (addrs != null) {
                                    for (int j = 0; j < addrs.length(); j++) ips.add(addrs.getString(j));
                                }
                            }
                        }
                    }
                }
            }
        }

        return ips;
    }
}
