package com.tachibana.downloader.ui.browser;

import android.net.Uri;

public final class BrowserAdBlocker
{
    private static final String[] HOSTS = {
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "googletagmanager.com",
            "google-analytics.com",
            "adnxs.com",
            "amazon-adsystem.com",
            "criteo.com",
            "criteo.net",
            "taboola.com",
            "outbrain.com",
            "scorecardresearch.com",
            "quantserve.com",
            "hotjar.com",
            "mixpanel.com",
            "segment.io",
            "adcolony.com",
            "applovin.com",
            "unityads.unity3d.com",
            "inmobi.com",
            "mopub.com",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "33across.com",
            "smartadserver.com",
            "adform.net",
            "chartbeat.com",
            "moatads.com",
            "adsafeprotected.com",
            "krxd.net",
            "demdex.net",
            "omtrdc.net",
            "everesttech.net"
    };

    private BrowserAdBlocker() {}

    public static boolean isBlocked(String url)
    {
        if (url == null)
            return false;
        Uri uri;
        try {
            uri = Uri.parse(url);
        } catch (Exception e) {
            return false;
        }
        String host = uri.getHost();
        if (host == null)
            return false;
        host = host.toLowerCase();
        for (String blocked : HOSTS) {
            if (host.equals(blocked) || host.endsWith("." + blocked))
                return true;
        }
        String path = uri.getPath();
        return path != null && (path.startsWith("/pagead/") || path.startsWith("/adserver/"));
    }
}
