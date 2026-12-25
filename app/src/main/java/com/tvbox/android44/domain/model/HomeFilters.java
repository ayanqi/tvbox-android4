package com.tvbox.android44.domain.model;

/** Filters the collection endpoint understands. Capability is tied to the actual request URLs. */
public final class HomeFilters {
    public static final HomeFilters NONE = new HomeFilters(null, null, null);
    public static final int YEAR = 1;
    public static final int AREA = 2;
    public static final int GENRE = 4;

    public final String year;
    public final String area;
    public final String genre;

    public HomeFilters(String year, String area, String genre) {
        this.year = year;
        this.area = area;
        this.genre = genre;
    }

    public String requestKey() {
        return part(year) + part(area) + part(genre);
    }

    private static String part(String value) {
        return value == null ? "0:" : value.length() + ":" + value;
    }

    public static int supportedBy(ApiLine source) {
        int common = YEAR | AREA | GENRE;
        for (String address : source.addresses()) common &= supportedBy(address);
        return common;
    }

    private static int supportedBy(String address) {
        if (address == null) return 0;
        while (address.endsWith("/")) address = address.substring(0, address.length() - 1);
        switch (address) {
            case "https://api.dyttcj.com/api.php/provide/vod/at/json":
            case "https://api.ffzyapi.com/api.php/provide/vod":
                return YEAR | AREA | GENRE;
            case "https://lzzyapi.com/api.php/provide/vod":
            case "https://apibfzy.com/api.php/provide/vod":
                return YEAR | AREA;
            case "https://360zy.com/api.php/provide/vod":
            case "https://www.mdzyapi.com/api.php/provide/vod":
            case "https://hhzyapi.com/api.php/provide/vod":
            case "https://subocj.com/api.php/provide/vod":
            case "https://api.maoyanapi.top/api.php/provide/vod":
            case "https://caiji.maotaizy.cc/api.php/provide/vod":
            case "https://iqiyizyapi.com/api.php/provide/vod":
            case "https://ckzy.me/api.php/provide/vod":
                return YEAR;
            default:
                return 0;
        }
    }
}
