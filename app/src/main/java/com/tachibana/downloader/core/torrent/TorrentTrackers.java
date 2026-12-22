package com.tachibana.downloader.core.torrent;

import android.text.TextUtils;

import java.util.LinkedHashSet;
import java.util.Set;

/*
 * Curated public trackers. They are merged with user supplied bt-tracker values
 * so torrents that ship without working trackers can still find peers.
 */
public final class TorrentTrackers
{
    private static final String[] DEFAULT = {
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.moeking.me:6969/announce",
            "udp://explodie.org:6969/announce",
            "udp://tracker.dler.org:6969/announce",
            "udp://tracker1.bt.moack.co.kr:80/announce",
            "udp://tracker.theoks.net:6969/announce",
            "udp://tracker.tiny-vps.com:6969/announce",
            "udp://tracker.0x7c0.com:6969/announce",
            "udp://tracker.qu.ax:6969/announce",
            "udp://tracker.fnix.net:6969/announce",
            "udp://tracker-udp.gbitt.info:80/announce",
            "https://tracker.tamersunion.org:443/announce",
            "https://tracker.gbitt.info:443/announce",
            "https://tracker.zhuqiy.com:443/announce"
    };

    private TorrentTrackers() {}

    public static String merge(String userTrackers)
    {
        Set<String> trackers = new LinkedHashSet<>();
        add(trackers, userTrackers);
        for (String tracker : DEFAULT)
            trackers.add(tracker);
        return TextUtils.join(",", trackers);
    }

    private static void add(Set<String> target, String value)
    {
        if (TextUtils.isEmpty(value))
            return;
        for (String item : value.split("[,\\n\\r]+")) {
            String tracker = item.trim();
            if (!tracker.isEmpty())
                target.add(tracker);
        }
    }
}
