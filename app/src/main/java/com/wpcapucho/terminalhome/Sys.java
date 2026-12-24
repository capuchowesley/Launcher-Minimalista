package com.wpcapucho.terminalhome;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;

import java.io.File;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

/** Informações reais do aparelho/rede. Nada é inventado: o que o Android
 *  não expõe para apps comuns é dito explicitamente. */
final class Sys {

    private Sys() {
    }

    static Intent batteryIntent(Context ctx) {
        return ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    static int batteryPercent(Context ctx) {
        Intent i = batteryIntent(ctx);
        if (i == null) return -1;
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return -1;
        return Math.round(level * 100f / scale);
    }

    static String batteryText(Context ctx) {
        Intent i = batteryIntent(ctx);
        if (i == null) return "bateria: informação indisponível";
        StringBuilder sb = new StringBuilder();
        sb.append("nível: ").append(batteryPercent(ctx)).append("%\n");
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        String statusText;
        switch (status) {
            case BatteryManager.BATTERY_STATUS_CHARGING: statusText = "carregando"; break;
            case BatteryManager.BATTERY_STATUS_DISCHARGING: statusText = "descarregando"; break;
            case BatteryManager.BATTERY_STATUS_FULL: statusText = "cheia"; break;
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: statusText = "não carregando"; break;
            default: statusText = "desconhecido"; break;
        }
        sb.append("estado: ").append(statusText).append('\n');
        int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        String plug = plugged == BatteryManager.BATTERY_PLUGGED_AC ? "tomada (AC)"
                : plugged == BatteryManager.BATTERY_PLUGGED_USB ? "USB"
                : plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS ? "sem fio" : "nenhuma fonte";
        sb.append("fonte: ").append(plug).append('\n');
        int temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        if (temp > 0) sb.append(String.format(Locale.US, "temperatura: %.1f °C%n", temp / 10f));
        int voltage = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
        if (voltage > 0) sb.append("voltagem: ").append(voltage).append(" mV\n");
        int health = i.getIntExtra(BatteryManager.EXTRA_HEALTH, -1);
        String healthText = health == BatteryManager.BATTERY_HEALTH_GOOD ? "boa"
                : health == BatteryManager.BATTERY_HEALTH_OVERHEAT ? "superaquecendo"
                : health == BatteryManager.BATTERY_HEALTH_DEAD ? "morta"
                : health == BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE ? "sobretensão"
                : "desconhecida";
        sb.append("saúde: ").append(healthText);
        return sb.toString();
    }

    static boolean isCharging(Context ctx) {
        Intent i = batteryIntent(ctx);
        if (i == null) return false;
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
    }

    /** true se há rede ativa com internet validada pelo Android. */
    static boolean isOnline(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network net = cm.getActiveNetwork();
        if (net == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        return caps != null
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    /**
     * Rótulo curto da rede para a linha de status da amostra:
     * wifi, 5g, 4g, 3g, 2g, ethernet, vpn ou dados. A geração celular
     * só é mostrada se o Android expuser sem permissão extra; senão
     * cai para "dados" em vez de inventar.
     */
    // getDataNetworkType pode lançar SecurityException sem permissão de
    // telefonia; tratamos e caímos para "dados" — nenhuma permissão nova.
    @android.annotation.SuppressLint("MissingPermission")
    static String networkLabel(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "sem rede";
        Network net = cm.getActiveNetwork();
        if (net == null) return "sem rede";
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        if (caps == null) return "rede";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            try {
                android.telephony.TelephonyManager tm =
                        (android.telephony.TelephonyManager) ctx.getSystemService(
                                Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    switch (tm.getDataNetworkType()) {
                        case android.telephony.TelephonyManager.NETWORK_TYPE_NR:
                            return "5g";
                        case android.telephony.TelephonyManager.NETWORK_TYPE_LTE:
                            return "4g";
                        case android.telephony.TelephonyManager.NETWORK_TYPE_UMTS:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_HSUPA:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_HSPA:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_0:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_A:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_B:
                            return "3g";
                        case android.telephony.TelephonyManager.NETWORK_TYPE_GPRS:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_EDGE:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_CDMA:
                        case android.telephony.TelephonyManager.NETWORK_TYPE_1xRTT:
                            return "2g";
                        default:
                            break;
                    }
                }
            } catch (SecurityException ignored) {
                // Sem permissão de telefonia: não inventa a geração.
            }
            return "dados";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "vpn";
        return "rede";
    }

    static String networkSummary(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "rede: ?";
        Network net = cm.getActiveNetwork();
        if (net == null) return "sem rede";
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        if (caps == null) return "rede: ?";
        String type = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "dados móveis"
                : caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet"
                : caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "VPN" : "outra";
        boolean internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        return type + (internet ? (validated ? " · internet ok" : " · sem validação de internet")
                : " · sem internet");
    }

    static String ifconfigText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                sb.append(ni.getName()).append(": flags=")
                        .append(ni.isUp() ? "UP" : "DOWN")
                        .append(ni.isLoopback() ? ",LOOPBACK" : "")
                        .append(" mtu=").append(ni.getMTU()).append('\n');
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    int pct = ip.indexOf('%');
                    if (pct > 0) ip = ip.substring(0, pct);
                    sb.append(ip.contains(":") ? "        inet6 " : "        inet  ")
                            .append(ip).append('\n');
                }
                byte[] mac = ni.getHardwareAddress();
                if (mac != null && mac.length == 6) {
                    // O Android mascara o MAC para apps comuns; mostramos o que vier.
                    StringBuilder m = new StringBuilder();
                    for (int i = 0; i < mac.length; i++) {
                        if (i > 0) m.append(':');
                        m.append(String.format(Locale.US, "%02x", mac[i]));
                    }
                    sb.append("        ether ").append(m).append('\n');
                }
            }
        } catch (Exception e) {
            sb.append("erro ao listar interfaces: ").append(e.getMessage()).append('\n');
        }
        sb.append("rede ativa: ").append(networkSummary(ctx));
        return sb.toString();
    }

    static String netstatText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("rede ativa: ").append(networkSummary(ctx)).append('\n');
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            Network net = cm.getActiveNetwork();
            LinkProperties lp = net != null ? cm.getLinkProperties(net) : null;
            if (lp != null) {
                sb.append("interface: ").append(lp.getInterfaceName()).append('\n');
                for (LinkAddress la : lp.getLinkAddresses()) {
                    sb.append("endereço: ").append(la.getAddress().getHostAddress())
                            .append('/').append(la.getPrefixLength()).append('\n');
                }
                for (InetAddress dns : lp.getDnsServers()) {
                    sb.append("dns: ").append(dns.getHostAddress()).append('\n');
                }
                lp.getRoutes().forEach(r -> {
                    if (r.isDefaultRoute() && r.getGateway() != null) {
                        sb.append("gateway: ").append(r.getGateway().getHostAddress()).append('\n');
                    }
                });
            }
            NetworkCapabilities caps = net != null ? cm.getNetworkCapabilities(net) : null;
            if (caps != null) {
                sb.append("downlink estimado: ").append(caps.getLinkDownstreamBandwidthKbps())
                        .append(" kbps\n");
                sb.append("uplink estimado: ").append(caps.getLinkUpstreamBandwidthKbps())
                        .append(" kbps\n");
            }
        }
        sb.append("(o Android não expõe a tabela de conexões para apps comuns)");
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    static String wifiText(Context ctx) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return "Wi-Fi indisponível neste aparelho";
        StringBuilder sb = new StringBuilder();
        sb.append("Wi-Fi: ").append(wm.isWifiEnabled() ? "ligado" : "desligado").append('\n');
        WifiInfo info = wm.getConnectionInfo();
        if (info != null) {
            String ssid = info.getSSID();
            if (ssid == null || ssid.contains("unknown")) {
                sb.append("SSID: (oculto pelo Android sem permissão de localização)\n");
            } else {
                sb.append("SSID: ").append(ssid).append('\n');
            }
            int ip = info.getIpAddress();
            if (ip != 0) {
                sb.append(String.format(Locale.US, "IP: %d.%d.%d.%d%n",
                        ip & 0xff, (ip >> 8) & 0xff, (ip >> 16) & 0xff, (ip >> 24) & 0xff));
            }
            if (info.getLinkSpeed() > 0) {
                sb.append("velocidade do link: ").append(info.getLinkSpeed()).append(" Mbps\n");
            }
            if (info.getFrequency() > 0) {
                sb.append("frequência: ").append(info.getFrequency()).append(" MHz\n");
            }
            sb.append("sinal (RSSI): ").append(info.getRssi()).append(" dBm");
        }
        return sb.toString();
    }

    /** IP local da interface Wi-Fi (para lanscan), ou null. */
    @SuppressWarnings("deprecation")
    static String wifiIp(Context ctx) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return null;
        WifiInfo info = wm.getConnectionInfo();
        if (info == null || info.getIpAddress() == 0) return null;
        int ip = info.getIpAddress();
        return String.format(Locale.US, "%d.%d.%d.%d",
                ip & 0xff, (ip >> 8) & 0xff, (ip >> 16) & 0xff, (ip >> 24) & 0xff);
    }

    static String sysinfoText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("aparelho: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            sb.append("RAM total: ").append(human(mi.totalMem))
                    .append(" · livre: ").append(human(mi.availMem))
                    .append(" (").append(Math.round(mi.availMem * 100f / mi.totalMem))
                    .append("% livre)\n");
        }
        try {
            File data = Environment.getDataDirectory();
            StatFs fs = new StatFs(data.getPath());
            long total = fs.getTotalBytes();
            long free = fs.getAvailableBytes();
            sb.append("armazenamento: ").append(human(free)).append(" livres de ")
                    .append(human(total)).append('\n');
        } catch (Exception ignored) {
        }
        long up = SystemClock.elapsedRealtime() / 1000;
        sb.append(String.format(Locale.US, "ligado há: %dd %02dh %02dm%n",
                up / 86400, (up % 86400) / 3600, (up % 3600) / 60));
        sb.append("bateria: ").append(batteryPercent(ctx)).append("%\n");
        sb.append("rede: ").append(networkSummary(ctx));
        return sb.toString();
    }

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int i = -1;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.US, "%.1f %s", v, units[i]);
    }
}
