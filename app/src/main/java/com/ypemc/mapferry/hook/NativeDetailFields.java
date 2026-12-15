package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.PlaceDetails;

/** Optional fields in the Maps 26.49 ordinary place-detail response. */
final class NativeDetailFields {
    private NativeDetailFields() {}

    static void append(NativePlaceResponse.Wire row, SearchClient.Result place) {
        PlaceDetails details = place.details;
        if (!details.category.isEmpty()) {
            // cqyu.E -> ooi.aP(): Maps' primary display category.
            row.text(7, details.category);
        }
        // cqyu.aU -> cqyw.d/j -> ooi.e()/f(): native aggregate rating and review count.
        // Maps considers scores below one star absent. Preserve missing count on the wire.
        boolean hasRating = details.rating >= 1 && details.rating <= 5;
        if (hasRating || details.reviewCount >= 0) {
            NativePlaceResponse.Wire aggregate = new NativePlaceResponse.Wire();
            if (hasRating) aggregate.decimal(8, (float) details.rating);
            if (details.reviewCount >= 0) aggregate.integer(9, details.reviewCount);
            row.message(80, aggregate);
        }
        NativeDetailHours.append(row, details.openingHours);
        NativeDetailContact.append(row, details);
        NativeDetailPhotos.append(row, place);
    }
}
