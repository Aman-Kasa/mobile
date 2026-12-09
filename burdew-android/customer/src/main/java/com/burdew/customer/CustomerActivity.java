package com.burdew.customer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.burdew.app.core.EritreanTime;
import com.burdew.app.core.PhoneNumbers;
import com.burdew.app.core.ServiceType;
import com.burdew.app.core.SmsRequestParser;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.Locale;

/**
 * The whole customer app: one form. Details are remembered on the phone so the next
 * request is one tap. Location comes from GPS (no internet). Sending hands a ready-made
 * message to the phone's own SMS app, so this app needs no SMS permission.
 */
public class CustomerActivity extends AppCompatActivity {

    private static final int PERMISSION_REQUEST = 1;
    private static final long GPS_TIMEOUT_MS = 90_000;
    private static final float GOOD_FIX_METRES = 20f;

    private SharedPreferences prefs;
    private RadioButton electricity, water;
    private EditText name, account, address, note;
    private TextView locationText, officeText, lastSent;
    private Button locationButton;

    private Double lat, lon;
    private Float accuracy;
    private long locationTime;

    private LocationManager lm;
    private LocationListener gpsListener;
    private Location best;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("dave_customer", MODE_PRIVATE);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        LinearLayout f = form();

        muted(f, getString(R.string.intro));

        section(f, R.string.service);
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        electricity = radio(group, R.string.electricity);
        water = radio(group, R.string.water);
        f.addView(group);

        name = field(f, R.string.full_name, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        account = field(f, R.string.account, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address = field(f, R.string.address, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        note = field(f, R.string.note, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);

        section(f, R.string.location);
        muted(f, getString(R.string.location_help));
        locationText = text(f, getString(R.string.no_location_yet));
        locationButton = button(f, R.string.use_my_location, true);
        locationButton.setOnClickListener(v -> findMe());

        Button send = button(f, R.string.send, false);
        send.setOnClickListener(v -> send(false));
        muted(f, getString(R.string.send_hint));

        officeText = muted(f, "");
        officeText.setOnClickListener(v -> askOfficeNumber(false));
        lastSent = muted(f, "");
        muted(f, getString(R.string.independent_notice));

        restore();
    }

    // ------------------------------------------------------------ remembered details

    private void restore() {
        boolean isWater = "WATER".equals(prefs.getString("service", "ELECTRICITY"));
        (isWater ? water : electricity).setChecked(true);
        name.setText(prefs.getString("name", ""));
        account.setText(prefs.getString("account", ""));
        address.setText(prefs.getString("address", ""));
        if (prefs.contains("lat")) {
            lat = Double.longBitsToDouble(prefs.getLong("lat", 0));
            lon = Double.longBitsToDouble(prefs.getLong("lon", 0));
            accuracy = prefs.contains("acc") ? prefs.getFloat("acc", 0) : null;
            locationTime = prefs.getLong("locTime", 0);
        }
        renderLocation();
        renderOffice();
        long sent = prefs.getLong("lastSent", 0);
        lastSent.setText(sent == 0 ? "" : getString(R.string.last_sent, EritreanTime.full(sent)));
    }

    private void saveDetails() {
        SharedPreferences.Editor e = prefs.edit()
                .putString("service", water.isChecked() ? "WATER" : "ELECTRICITY")
                .putString("name", val(name))
                .putString("account", val(account))
                .putString("address", val(address));
        if (lat != null) {
            e.putLong("lat", Double.doubleToRawLongBits(lat)).putLong("lon", Double.doubleToRawLongBits(lon))
                    .putLong("locTime", locationTime);
            if (accuracy != null) e.putFloat("acc", accuracy); else e.remove("acc");
        } else {
            e.remove("lat").remove("lon").remove("acc").remove("locTime");
        }
        e.apply();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveDetails();
    }

    // ------------------------------------------------------------ office number

    private String officeNumber() {
        String n = prefs.getString("office", null);
        return n != null ? n : BuildConfig.OFFICE_NUMBER;
    }

    private void renderOffice() {
        String n = officeNumber();
        officeText.setText(n == null || n.isEmpty() ? getString(R.string.office_number_needed)
                : getString(R.string.sending_to, n) + "  ·  " + getString(R.string.change));
    }

    private void askOfficeNumber(boolean thenSend) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        box.setPadding(p, p / 2, p, 0);
        EditText number = field(box, R.string.office_number, InputType.TYPE_CLASS_PHONE);
        number.setText(officeNumber());
        new AlertDialog.Builder(this).setTitle(R.string.office_number).setView(box)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String norm = PhoneNumbers.normalize(val(number));
                    if (!PhoneNumbers.isPlausible(norm)) { toast(getString(R.string.invalid_number)); return; }
                    prefs.edit().putString("office", norm).apply();
                    renderOffice();
                    if (thenSend) send(false);
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    // ------------------------------------------------------------ GPS (no internet)

    private void renderLocation() {
        if (lat == null) {
            locationText.setText(R.string.no_location_yet);
            locationButton.setText(R.string.use_my_location);
            return;
        }
        String acc = accuracy == null ? "" : String.format(Locale.ROOT, "(±%d m)", Math.round(accuracy));
        locationText.setText(getString(R.string.location_value,
                String.format(Locale.ROOT, "%.5f, %.5f", lat, lon), acc, EritreanTime.full(locationTime)));
        locationButton.setText(R.string.refresh_location);
    }

    private boolean hasPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    private void findMe() {
        if (!hasPermission()) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, PERMISSION_REQUEST);
            return;
        }
        if (lm == null || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            new AlertDialog.Builder(this).setMessage(R.string.gps_off)
                    .setPositiveButton(R.string.open_settings, (d, w) ->
                            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        stopGps();
        best = null;
        locationButton.setEnabled(false);
        locationText.setText(R.string.waiting_gps);
        gpsListener = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                if (best == null || l.getAccuracy() < best.getAccuracy()) best = l;
                if (l.hasAccuracy() && l.getAccuracy() <= GOOD_FIX_METRES) finishGps(l);
            }
            @Override public void onStatusChanged(String p, int s, Bundle b) {}
            @Override public void onProviderEnabled(String p) {}
            @Override public void onProviderDisabled(String p) { finishGps(best); }
        };
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gpsListener, Looper.getMainLooper());
        handler.postDelayed(() -> finishGps(best), GPS_TIMEOUT_MS);
    }

    private void finishGps(Location l) {
        if (gpsListener == null) return; // already finished
        stopGps();
        locationButton.setEnabled(true);
        if (l == null) {
            renderLocation();
            toast(getString(R.string.gps_timeout));
            return;
        }
        lat = l.getLatitude();
        lon = l.getLongitude();
        accuracy = l.hasAccuracy() ? l.getAccuracy() : null;
        locationTime = System.currentTimeMillis();
        saveDetails();
        renderLocation();
        if (accuracy != null && accuracy > 50) toast(getString(R.string.weak_fix, Math.round(accuracy)));
    }

    private void stopGps() {
        handler.removeCallbacksAndMessages(null);
        if (gpsListener != null && lm != null) lm.removeUpdates(gpsListener);
        gpsListener = null;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] p, @NonNull int[] g) {
        super.onRequestPermissionsResult(requestCode, p, g);
        if (requestCode != PERMISSION_REQUEST) return;
        if (hasPermission()) findMe(); else toast(getString(R.string.no_permission));
    }

    @Override
    protected void onDestroy() {
        stopGps();
        super.onDestroy();
    }

    // ------------------------------------------------------------ send

    private void send(boolean confirmedNoLocation) {
        if (val(name).isEmpty()) { name.setError(getString(R.string.missing_name)); name.requestFocus(); return; }
        if (val(account).isEmpty()) { account.setError(getString(R.string.missing_account)); account.requestFocus(); return; }
        String office = officeNumber();
        if (office == null || office.isEmpty()) { askOfficeNumber(true); return; }
        if (lat == null && !confirmedNoLocation) {
            new AlertDialog.Builder(this).setMessage(R.string.send_without_location)
                    .setPositiveButton(R.string.add_location, (d, w) -> findMe())
                    .setNegativeButton(R.string.send_anyway, (d, w) -> send(true)).show();
            return;
        }
        saveDetails();
        String body = SmsRequestParser.compose(water.isChecked() ? ServiceType.WATER : ServiceType.ELECTRICITY,
                val(name), val(address), val(account), val(note), lat, lon, accuracy);
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + office)).putExtra("sms_body", body);
        if (i.resolveActivity(getPackageManager()) == null) { toast(getString(R.string.no_sms_app)); return; }
        long now = System.currentTimeMillis();
        prefs.edit().putLong("lastSent", now).apply();
        lastSent.setText(getString(R.string.last_sent, EritreanTime.full(now)));
        note.setText("");
        startActivity(i);
    }

    // ------------------------------------------------------------ tiny UI toolkit

    private LinearLayout form() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        root.setPadding(p, p, p, p * 2);
        scroll.addView(root);
        setContentView(scroll);
        return root;
    }

    private EditText field(ViewGroup parent, int label, int type) {
        TextInputLayout til = new TextInputLayout(this);
        til.setHint(getString(label));
        TextInputEditText e = new TextInputEditText(til.getContext());
        e.setInputType(type);
        til.addView(e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        parent.addView(til, lp);
        return e;
    }

    private RadioButton radio(RadioGroup g, int label) {
        RadioButton r = new RadioButton(this);
        r.setText(label);
        r.setTextSize(16);
        r.setPadding(0, 0, dp(24), 0);
        g.addView(r);
        return r;
    }

    private void section(LinearLayout parent, int label) {
        TextView t = text(parent, getString(label));
        t.setTextColor(ContextCompat.getColor(this, R.color.burdew_primary));
        t.setTextSize(16);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        ((LinearLayout.LayoutParams) t.getLayoutParams()).topMargin = dp(18);
    }

    private TextView text(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setTextColor(ContextCompat.getColor(this, R.color.burdew_text));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        parent.addView(t, lp);
        return t;
    }

    private TextView muted(LinearLayout parent, String s) {
        TextView t = text(parent, s);
        t.setTextSize(13);
        t.setTextColor(ContextCompat.getColor(this, R.color.burdew_text_muted));
        return t;
    }

    private Button button(LinearLayout parent, int label, boolean outlined) {
        MaterialButton b = outlined
                ? new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                : new MaterialButton(this);
        b.setText(label);
        b.setMinHeight(dp(56));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        parent.addView(b, lp);
        return b;
    }

    private static String val(EditText e) {
        return e.getText() == null ? "" : e.getText().toString().trim();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
