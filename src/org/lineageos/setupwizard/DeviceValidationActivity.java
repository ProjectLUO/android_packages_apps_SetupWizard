/*
 * SPDX-FileCopyrightText: 2024-2025 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.setupwizard;

import static org.lineageos.setupwizard.SetupWizardApp.LOGV;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.app.ActivityCompat;

import com.google.android.setupcompat.util.ResultCodes;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class DeviceValidationActivity extends BaseSetupWizardActivity {
    private static final String TAG = DeviceValidationActivity.class.getSimpleName();

    private static final int REQUEST_READ_PHONE_STATE = 1;
    private static final String VALIDATION_URL = "https://dummy/api/device-validation";

    private ProgressBar mProgressBar;
    private TextView mStatusText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        onSetupStart();

        // Set the layout for this activity
        setContentView(R.layout.device_validation_activity);

        // Initialize UI components
        mProgressBar = findViewById(R.id.validation_progress);
        mStatusText = findViewById(R.id.validation_status);

        // Hide the next button as validation is automatic
        hideNextButton();

        // Check for phone state permission and start validation
        if (hasReadPhoneStatePermission()) {
            startValidation();
        } else {
            requestReadPhoneStatePermission();
        }
    }

    private boolean hasReadPhoneStatePermission() {
        return ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_PRIVILEGED_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestReadPhoneStatePermission() {
        ActivityCompat.requestPermissions(this,
                new String[]{Manifest.permission.READ_PRIVILEGED_PHONE_STATE},
                REQUEST_READ_PHONE_STATE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_READ_PHONE_STATE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startValidation();
            } else {
                Log.e(TAG, "Permission denied for READ_PRIVILEGED_PHONE_STATE");
                // Handle the case where permission is denied
                mStatusText.setText(getString(R.string.validation_permission_denied));
                handleValidationError(getString(R.string.validation_permission_denied));
            }
        }
    }

    private void startValidation() {
        // Check network connectivity before starting validation
        if (!isNetworkConnected()) {
            mStatusText.setText("No network connection. Please connect to the internet.");
            handleValidationError("No network connection available");
            return;
        }

        mStatusText.setText(getString(R.string.validation_in_progress));
        mProgressBar.setVisibility(View.VISIBLE);

        // Start the validation in a background task
        new ValidateDeviceTask().execute();
    }

    private boolean isNetworkConnected() {
        ConnectivityManager connectivityManager =
            (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager != null) {
            NetworkInfo activeNetwork = connectivityManager.getActiveNetworkInfo();
            return activeNetwork != null && activeNetwork.isConnected();
        }
        return false;
    }

    private class ValidateDeviceTask extends AsyncTask<Void, Void, String> {
        @Override
        protected String doInBackground(Void... voids) {
            try {
                // Get the device IMEI
                String imei = getDeviceImei();
                if (imei == null || imei.isEmpty()) {
                    Log.e(TAG, "Could not retrieve device IMEI");
                    return "{\"result\":\"failed\",\"message\":\"Could not retrieve device identifier\"}";
                }

                // Create JSON payload
                JSONObject jsonPayload = new JSONObject();
                jsonPayload.put("imei", imei);

                // Send the request to the server
                return sendValidationRequest(jsonPayload.toString());
            } catch (Exception e) {
                Log.e(TAG, "Error during validation", e);
                return "{\"result\":\"failed\",\"message\":\"" + e.getMessage() + "\"}";
            }
        }

        @Override
        protected void onPostExecute(String serverResponse) {
            try {
                JSONObject response = new JSONObject(serverResponse);
                String result = response.getString("result");

                if ("success".equals(result)) {
                    // Validation passed, proceed to next step
                    mStatusText.setText(getString(R.string.validation_success));
                    new Handler(Looper.getMainLooper()).postDelayed(() -> onNextPressed(), 1000);
                } else if ("failed".equals(result)) {
                    // Validation failed
                    String message = response.optString("message", getString(R.string.validation_failed));
                    mStatusText.setText(getString(R.string.validation_failed));
                    handleValidationError(message);
                } else {
                    // Unexpected response
                    mStatusText.setText(getString(R.string.validation_error));
                    handleValidationError(getString(R.string.validation_error));
                }
            } catch (Exception e) {
                Log.e(TAG, "Error parsing server response", e);
                mStatusText.setText(getString(R.string.validation_error));
                handleValidationError(getString(R.string.validation_error));
            }
        }
    }

    private void handleValidationError(String message) {
        mProgressBar.setVisibility(View.GONE);
        Log.e(TAG, "Device validation failed: " + message);

        // Show error message to user before restarting
        mStatusText.setText("Device validation failed. Restarting device...");

        // Add a delay before restarting to ensure the message is visible
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            restartDevice();
        }, 3000); // Wait 3 seconds before restarting
    }

    private void restartDevice() {
        PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            powerManager.reboot(null);
        } else {
            // Fallback method if PowerManager is not available
            Intent intent = new Intent(Intent.ACTION_REBOOT);
            intent.putExtra("nowait", 1);
            intent.putExtra("interval", 1);
            intent.putExtra("window", 0);
            sendBroadcast(intent);
        }
    }

    @SuppressLint("MissingPermission")
    private String getDeviceImei() {
        try {
            TelephonyManager telephonyManager = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (telephonyManager != null) {
                // For devices with phone capabilities
                // Use getImei() for API 26+, but this requires READ_PRIVILEGED_PHONE_STATE
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    return telephonyManager.getImei();
                } else {
                    // On older versions, try getDeviceId() which might return IMEI on some devices
                    return telephonyManager.getDeviceId();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error getting IMEI/Device ID", e);
        }
        return null;
    }

    private String sendValidationRequest(String jsonPayload) {
        try {
            URL url = new URL(VALIDATION_URL);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();

            // Set up connection properties
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            connection.setDoOutput(true);

            // Send JSON payload
            DataOutputStream outputStream = new DataOutputStream(connection.getOutputStream());
            outputStream.writeBytes(jsonPayload);
            outputStream.flush();
            outputStream.close();

            // Get response
            int responseCode = connection.getResponseCode();
            if (responseCode == HttpURLConnection.HTTP_OK) {
                InputStream inputStream = connection.getInputStream();
                BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(inputStream));
                StringBuilder response = new StringBuilder();
                String line;

                while ((line = bufferedReader.readLine()) != null) {
                    response.append(line);
                }

                bufferedReader.close();
                inputStream.close();

                return response.toString();
            } else {
                Log.e(TAG, "Server returned response code: " + responseCode);
                return "{\"result\":\"failed\",\"message\":\"Server returned error code: " + responseCode + "\"}";
            }
        } catch (Exception e) {
            Log.e(TAG, "Error sending validation request", e);
            return "{\"result\":\"failed\",\"message\":\"" + e.getMessage() + "\"}";
        }
    }

    @Override
    protected int getLayoutResId() {
        // This will be overridden by setContentView()
        return -1;
    }

    @Override
    protected int getTitleResId() {
        return R.string.device_validation_title;
    }
}