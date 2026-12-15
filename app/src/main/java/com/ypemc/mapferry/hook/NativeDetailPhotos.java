package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.ipc.SearchClient;

/** Photo metadata on a 26.49 placemark. Maps selects the cover from the ordered gallery. */
final class NativeDetailPhotos {
    private NativeDetailPhotos() {}

    static void append(NativePlaceResponse.Wire row, SearchClient.Result place) {
        if (place.details.photoUrls.isEmpty()) return;
        NativePlaceResponse.Wire gallery = new NativePlaceResponse.Wire();
        for (String url : place.details.photoUrls) {
            NativePlaceResponse.Wire photo = new NativePlaceResponse.Wire();
            photo.text(5, url);         // crao.m: image URL
            gallery.message(1, photo); // crbc.b: photos in provider order
            row.message(22, photo);    // cqyu.M: gallery used by the card carousel, ooi.bH()
        }
        row.message(45, gallery);      // cqyu.L: ooi.aC() gallery, ooi.aB() cover fallback
    }
}
