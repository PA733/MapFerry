package cn.mapsbridge.ipc;

final class SearchWire {
    static final int QUERY = 1;
    static final int RESULTS = 2;
    static final int ERROR = 3;
    static final int REQUEST_CENTER = 4;
    static final int QUERY_WITH_CENTER = 5;
    static final int CANCEL = 6;
    static final int CHECK_SUGGESTIONS = 7;
    static final int REQUEST_SUGGESTION_TEXT = 8;
    static final int SUGGEST = 9;
    static final String MODULE = "cn.mapsbridge";
    static final String SERVICE = "cn.mapsbridge.ipc.SearchService";
    static final String MAPS = "com.google.android.apps.maps";
    static final String TEXT = "query";
    static final String SOURCE = "source";
    static final String PROVIDER = "provider";
    static final String ROWS = "places";
    static final String NAME = "name";
    static final String ADDRESS = "address";
    static final String ID = "id";
    static final String LATITUDE = "wgs84Latitude";
    static final String LONGITUDE = "wgs84Longitude";
    static final String CENTER_AVAILABLE = "hasWgs84Center";
    static final String CENTER_LAT = "centerLatitude";
    static final String CENTER_LON = "centerLongitude";
    static final String SCOPE = "scope";
    static final String DISTANCE = "distanceMeters";
    static final String MESSAGE = "message";
    static final String SETTINGS = "settings";
    static final int MAX_CHARS = 80;

    private SearchWire() {}
}
