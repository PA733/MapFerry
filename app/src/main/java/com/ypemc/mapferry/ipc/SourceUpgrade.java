package com.ypemc.mapferry.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.ypemc.mapferry.ui.SearchSettings;

/** Existing users who have already saved a source do not need to open settings again on upgrade. */
public final class SourceUpgrade extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            SearchSettings.Engines engines = new SearchSettings(context).engines();
            if (engines.search() != null || engines.routes() || engines.basemap()) SourceAccess.grantToMaps(context);
            SourceAccess.publishBasemap(context);
        }
    }
}
