package gr.s8.radio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Gets the answers from Android's installer during an app update. */
public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT); // "Do you want to update this app?"
            if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        String pkg = i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
        String message = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (SystemMode.PKG.equals(pkg) && SystemMode.peek() != null) SystemMode.peek().onInstallStatus(status, message);
        else Updates.get(c).onInstallStatus(status, message);
    }
}
