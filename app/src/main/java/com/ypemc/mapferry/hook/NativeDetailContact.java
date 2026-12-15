package com.ypemc.mapferry.hook;

import java.util.regex.Pattern;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.PlaceDetails;

/** Phone numbers on the 26.49 native place sheet. */
final class NativeDetailContact {
    private static final Pattern SEPARATORS = Pattern.compile("[;；,，|、]");
    private static final Pattern DIAL_FORMATTING = Pattern.compile("[- ()]");
    private static final Pattern NUMBER = Pattern.compile("\\+?[0-9]{3,15}");

    private NativeDetailContact() {}

    static void append(Wire row, PlaceDetails details) {
        if (details.phone == null || details.phone.isEmpty()) return;
        Wire business = new Wire();
        for (String candidate : SEPARATORS.split(details.phone)) {
            String display = candidate.trim();
            String dial = DIAL_FORMATTING.matcher(display).replaceAll("");
            // Keep extensions, prose and dial commands out of the native telephone action.
            if (!NUMBER.matcher(dial).matches()) continue;
            Wire number = new Wire();
            number.text(1, display); // ccli.c -> ooi.bl() -> PhoneViewModelImpl
            number.text(4, dial);    // ccli.f -> ooi.bm() -> auvt.c / ACTION_DIAL
            business.message(37, number);
        }
        if (business.size() == 0) return;
        row.message(6, business); // cqyu.D -> cqyd.c
        // asqs.m() uses the complete ccnk.b list in place of its default two buttons.
        // aspq still decides whether the device can dial this place's number.
        Wire actions = new Wire();
        action(actions, 1);  // DIRECTIONS
        action(actions, 6);  // START_NAVIGATION
        action(actions, 8);  // CALL
        row.message(141, actions); // cqyu.bq, consumed by the placesheet action bar
    }

    private static void action(Wire actions, int type) {
        Wire button = new Wire();
        button.integer(1, type);
        actions.message(1, button);
    }
}
