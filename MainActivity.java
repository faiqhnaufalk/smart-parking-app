package com.example.BluetoohSmartParking.activities.main;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import android.view.View;
import android.util.Log;

import androidx.appcompat.app.AlertDialog;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.example.BluetoohSmartParking.activities.user.DaftarUserActivity;
import com.example.BluetoohSmartParking.activities.parking.HistoriParkirActivity;
import com.example.BluetoohSmartParking.activities.user.ListUserActivity;
import com.example.BluetoohSmartParking.R;
import com.google.firebase.database.*;
import com.google.firebase.auth.FirebaseAuth;

import android.content.pm.PackageManager;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;

import androidx.core.app.NotificationCompat;

import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.*;

import android.Manifest;
import android.os.Build;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.atomic.AtomicReference;

import com.example.BluetoohSmartParking.activities.auth.LoginActivity;

public class MainActivity extends AppCompatActivity {
    private Button btnConnect;
    private Button btnGate;
    private Button btnUserMenu, btnHistori;
    private Button btnTambahUser, btnListUser;
    private Button btnLogout;
    private TextView etStatus;


    private boolean hasShownConnectedPopup = false;

    private TextView txtNama, txtEmail, txtRole;

    private BluetoothAdapter bluetoothAdapter;
    private BluetoothSocket bluetoothSocket;
    private OutputStream outputStream;
    private boolean isConnected = false;
    private boolean hasSentUser = false;

    private Set<String> processedQueue = new HashSet<>();

    private final UUID MY_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private DatabaseReference dbRef, historiRef;
    private String userId;
    private String uidUser;
    private String namaUser;
    private String kendaraanUser;

    private View indicatorBluetooth;

    private String roleUser;

    private String deviceAddress; // dari Firebase
    private String deviceId;
    private String activeHistoriId = null;

    private boolean simulationMode = false;
    private StringBuilder messageBuffer = new StringBuilder();
    private boolean isProcessingGate = false;
    private boolean isManualDisconnect = false;
    private boolean isConnecting = false;
    private Set<String> processedGateOpened = new HashSet<>();
    private ValueEventListener parkingListener;
    private Handler pingHandler = new Handler(Looper.getMainLooper());
    private boolean isAppActive = true;
    private boolean isSending = false;
    private long lastPing = 0;
    private long lastTrigger = 0;
    private ParkingState parkingState = ParkingState.IDLE;
    private Query parkingQuery;

    private enum ParkingState {
        IDLE,
        WAITING,
        ENTERING,
        PARKED,
        EXITING
    }

    private enum BluetoothState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED
    }

    private boolean isState(ParkingState state) {
        return parkingState == state;
    }

    private Map<String, Integer> retryMap = new HashMap<>();

    private Set<String> processedVehiclePassed = new HashSet<>();
    private Map<String, Long> retryTimeMap = new HashMap<>();
    private BluetoothState bluetoothState = BluetoothState.DISCONNECTED;

    private boolean isBluetooth(BluetoothState state) {
        return bluetoothState == state;
    }

    private boolean fifoLock = false;
    private boolean isExiting = false;
    private final androidx.activity.result.ActivityResultLauncher<Intent> bluetoothLauncher =
            registerForActivityResult(
                    new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
                    result -> {

                        if (bluetoothAdapter.isEnabled()) {

                            Toast.makeText(this, "Bluetooth aktif", Toast.LENGTH_SHORT).show();

                            // 🔥 AUTO CONNECT SETELAH AKTIF
                            if (deviceAddress != null && !deviceAddress.isEmpty()) {
                                connectBluetooth();
                                if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
                            }

                        } else {
                            Toast.makeText(this, "Bluetooth tidak diaktifkan", Toast.LENGTH_SHORT).show();
                        }

                    }
            );

    private void setState(ParkingState newState) {
        parkingState = newState;

        Log.d("STATE", "Parking -> " + newState);

        runOnUiThread(() -> {
            switch (newState) {
                case IDLE:
                    btnGate.setText("MASUK PARKIR");
                    btnGate.setEnabled(true);

                    new Handler(Looper.getMainLooper()).postDelayed(() -> {

                        if (isState(ParkingState.IDLE) && !fifoLock) {
                            prosesAntrianFIFO();
                            Log.d("FIFO", "AUTO RETRY FIFO dari IDLE");
                        }

                    }, 3000);
                    break;


                case WAITING:
                    btnGate.setText("MENUNGGU...");
                    btnGate.setEnabled(false);
                    break;

                case ENTERING:
                    btnGate.setText("MASUK...");
                    btnGate.setEnabled(false);
                    break;

                case PARKED:
                    btnGate.setText("KELUAR PARKIR");
                    btnGate.setEnabled(true);
                    break;

                case EXITING:
                    btnGate.setText("KELUAR...");
                    btnGate.setEnabled(false);
                    break;
            }
        });
    }

    private void setBluetoothState(BluetoothState state) {
        bluetoothState = state;

        Log.d("STATE", "Bluetooth -> " + state);

        runOnUiThread(() -> {
            switch (state) {
                case DISCONNECTED:
                    etStatus.setText("Disconnected");
                    btnConnect.setText("Connect Bluetooth");
                    btnGate.setEnabled(false);
                    break;

                case CONNECTING:
                    etStatus.setText("Connecting...");
                    break;

                case CONNECTED:
                    etStatus.setText("Connected");
                    btnConnect.setText("Disconnect Bluetooth");
                    btnGate.setEnabled(true);
                    break;
            }
        });
    }

    DatabaseReference logRef;
    String currentLogId;
    private Map<String, String> historiMap = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            Log.e("CRASH_HANDLER", "Crash dari thread", throwable);
        });

        setContentView(com.example.BluetoohSmartParking.R.layout.activity_main);
        checkPermissionsAndStartBluetooth();

        txtNama = findViewById(com.example.BluetoohSmartParking.R.id.txtNama);
        txtEmail = findViewById(com.example.BluetoohSmartParking.R.id.txtEmail);
        txtRole = findViewById(com.example.BluetoohSmartParking.R.id.txtRole);


        // UI
        btnConnect = findViewById(com.example.BluetoohSmartParking.R.id.btnConnect);
        btnGate = findViewById(R.id.btnGate);
        btnUserMenu = findViewById(com.example.BluetoohSmartParking.R.id.btnUserMenu);
        btnHistori = findViewById(com.example.BluetoohSmartParking.R.id.btnHistori);
        etStatus = findViewById(com.example.BluetoohSmartParking.R.id.etStatus);
        etStatus.setText("Disconnected");
        etStatus.setTextColor(getResources().getColor(android.R.color.holo_red_dark));

        btnConnect.setText("Connect Bluetooth");
        btnGate.setEnabled(false);

        btnLogout = findViewById(com.example.BluetoohSmartParking.R.id.btnLogout);
        btnTambahUser = findViewById(com.example.BluetoohSmartParking.R.id.btnTambahUser);
        btnListUser = findViewById(com.example.BluetoohSmartParking.R.id.btnListUser);

        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();

        if (indicatorBluetooth != null) {
            indicatorBluetooth.setBackgroundColor(
                    getResources().getColor(android.R.color.holo_green_dark)
            );
        }

        pingHandler.postDelayed(new Runnable() {
            @Override
            public void run() {

                if (!isSending && isConnected && outputStream != null &&
                        System.currentTimeMillis() - lastPing > 3000) {

                    sendCommand("PING");
                    lastPing = System.currentTimeMillis();
                }

                pingHandler.postDelayed(this, 2000); // 🔥 loop terus
            }
        }, 2000);


        if (FirebaseAuth.getInstance().getCurrentUser() == null) {

            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        userId = FirebaseAuth.getInstance().getCurrentUser().getUid();
        Log.d("USER_DEBUG", "UID LOGIN: " + userId);
        activeHistoriId = null;


        // Firebase
        dbRef = FirebaseDatabase.getInstance()
                .getReference("SmartParking");
        dbRef.child("test_connection").setValue("Firebase OK");

        historiRef = FirebaseDatabase.getInstance()
                .getReference("SmartParking")
                .child("users")
                .child(userId)
                .child("histori_parkir");

        // Tombol koneksi
        btnConnect.setOnClickListener(v -> {

            if (!isConnected) {

                if (namaUser != null) {
                    connectBluetooth();
                    if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
                } else {
                    Toast.makeText(this, "Data user belum siap", Toast.LENGTH_SHORT).show();
                }

            } else {

                disconnectBluetooth();
                hasSentUser = false;
                hasShownConnectedPopup = false;
                processedQueue.clear();
                processedGateOpened.clear();
            }
        });

        // Tombol Gate
        btnGate.setOnClickListener(v -> {

            if (!isBluetooth(BluetoothState.CONNECTED)) {
                Toast.makeText(this, "Bluetooth belum connect", Toast.LENGTH_SHORT).show();
                return;
            }

            switch (parkingState) {

                case IDLE:
                    masukParkir();
                    break;

                case PARKED:
                    keluarParkir();
                    break;

                case WAITING:
                case ENTERING:
                case EXITING:
                    Toast.makeText(this, "Masih proses...", Toast.LENGTH_SHORT).show();
                    break;
            }
        });


        // Histori
        btnHistori.setOnClickListener(v -> {
            Intent intent = new Intent(MainActivity.this,
                    HistoriParkirActivity.class);
            intent.putExtra("USER_ID", userId);
            intent.putExtra("ROLE", roleUser); // TAMBAHKAN INI
            startActivity(intent);
        });

        // USER MANAGEMENT MENU
        btnUserMenu.setOnClickListener(v -> {
            if (btnTambahUser.getVisibility() == View.GONE) {
                btnTambahUser.setVisibility(View.VISIBLE);
                btnListUser.setVisibility(View.VISIBLE);
            } else {
                btnTambahUser.setVisibility(View.GONE);
                btnListUser.setVisibility(View.GONE);
            }
        });

        btnTambahUser.setOnClickListener(v ->
                startActivity(new Intent(
                        MainActivity.this,
                        DaftarUserActivity.class)));

        btnListUser.setOnClickListener(v ->
                startActivity(new Intent(
                        MainActivity.this,
                        ListUserActivity.class)));

        DatabaseReference databaseRef = FirebaseDatabase.getInstance()
                .getReference("SmartParking")
                .child("users")
                .child(userId);
        databaseRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    // ✅ TAMBAHKAN DI SINI
                    String status = snapshot.child("status").getValue(String.class);
                    if ("nonaktif".equals(status)) {
                        Toast.makeText(MainActivity.this,
                                "Akun Anda dinonaktifkan",
                                Toast.LENGTH_LONG).show();
                        FirebaseAuth.getInstance().signOut();
                        startActivity(new Intent(MainActivity.this, LoginActivity.class));
                        finish();
                        return;
                    }

                    // ===============================
                    // LANJUT KODE LAMA
                    // ===============================
                    Log.d("FIREBASE_DEBUG", snapshot.getValue().toString());
                    String nama = snapshot.child("nama").getValue(String.class);
                    String email = snapshot.child("email").getValue(String.class);
                    String role = snapshot.child("role").getValue(String.class);
                    roleUser = role;
                    String kendaraan = snapshot.child("kendaraan").getValue(String.class);
                    uidUser = userId;
                    namaUser = nama;
                    kendaraanUser = kendaraan;
                    autoConnectUser();

                    if (nama == null) nama = "-";
                    if (email == null) email = "-";
                    if (role == null) role = "user";

                    txtNama.setText("Nama : " + nama);
                    txtEmail.setText("Email : " + email);
                    txtRole.setText("Role : " + role);
                    listenParkingStatusRealtime();
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
            }
        });

        // HISTORI
        DatabaseReference roleRef = FirebaseDatabase.getInstance()
                .getReference("SmartParking")
                .child("users")
                .child(userId)
                .child("role");
        roleRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String role = snapshot.getValue(String.class);
                if (!"admin".equals(role)) {
                    btnUserMenu.setVisibility(View.GONE);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
            }
        });

        btnLogout.setOnClickListener(v -> {

            isAppActive = false; // 🔥 TAMBAHAN PENTING
            isManualDisconnect = true;
            activeHistoriId = null;
            if (parkingListener != null) {
                historiRef.removeEventListener(parkingListener);
            }

            disconnectBluetooth(true);
            FirebaseAuth.getInstance().signOut();
            Intent intent = new Intent(MainActivity.this, LoginActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
        });
    }

    private void startBluetooth() {
        if (bluetoothAdapter != null && !bluetoothAdapter.isEnabled()) {
            Intent enableBtIntent =
                    new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            bluetoothLauncher.launch(enableBtIntent);
        }
    }

    private void checkPermissionsAndStartBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                }, 100);
                return; // ⛔ penting: stop di sini
            }
        }
        startBluetooth();
    }

    private void checkParkingStatus() {

        historiRef.orderByChild("status")
                .equalTo("Masuk")
                .limitToLast(1)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (snapshot.exists()) {
                            for (DataSnapshot d : snapshot.getChildren()) {
                                activeHistoriId = d.getKey();
                            }
                            btnGate.setText("KELUAR PARKIR");
                        } else {
                            activeHistoriId = null;
                            btnGate.setText("MASUK PARKIR");
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                    }
                });
    }

    private void listenParkingStatusRealtime() {

        parkingListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    activeHistoriId = snapshot.getChildren().iterator().next().getKey();
                    setState(ParkingState.PARKED);
                } else {
                    activeHistoriId = null;
                    setState(ParkingState.IDLE);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
            }
        };

        // 🔥 SIMPAN QUERY-NYA
        parkingQuery = historiRef
                .orderByChild("status")
                .equalTo("Masuk")
                .limitToLast(1);

        parkingQuery.removeEventListener(parkingListener);
        parkingQuery.addValueEventListener(parkingListener);
    }

    private void masukParkir() {
        btnGate.setEnabled(false);
        Log.d("FLOW", "TOMBOL MASUK DITEKAN");

        Log.d("DEBUG_DEVICE", "deviceId saat masukParkir: " + deviceId);

        if (deviceId == null || deviceId.isEmpty()) {
            Log.e("FLOW", "Device ID NULL / KOSONG");
            Toast.makeText(this, "Device belum siap", Toast.LENGTH_SHORT).show();
            return;
        }

        Log.d("FLOW", "LANJUT bukaGate()");
        bukaGate();

        Toast.makeText(this,
                "Masuk antrian parkir",
                Toast.LENGTH_SHORT).show();
    }

    private void bukaGate() {
        btnGate.setEnabled(true);
        Log.d("FLOW", "MASUK bukaGate()");

        if (deviceId == null || deviceId.isEmpty()) {
            Toast.makeText(this, "Device belum siap", Toast.LENGTH_SHORT).show();
            return;
        }

        DatabaseReference queueRef = dbRef.child("queue");

        queueRef.orderByChild("uid")
                .equalTo(userId)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {

                        boolean sudahAntri = false;

                        for (DataSnapshot d : snapshot.getChildren()) {
                            String status = d.child("status").getValue(String.class);
                            if ("waiting".equals(status) || "processing".equals(status)) {
                                sudahAntri = true;
                                break;
                            }
                        }

                        if (sudahAntri) {
                            Toast.makeText(MainActivity.this,
                                    "Anda sudah dalam antrian",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }

                        String id = queueRef.push().getKey();

                        Map<String, Object> data = new HashMap<>();
                        data.put("device_id", deviceId);
                        data.put("user", namaUser);
                        data.put("uid", userId);
                        data.put("kendaraan", kendaraanUser);
                        data.put("time", System.currentTimeMillis());
                        data.put("status", "waiting");

                        queueRef.child(id).setValue(data).addOnSuccessListener(unused -> {
                            Log.d("TEST_QUEUE", "Masuk queue | id=" + id + " | user=" + namaUser);

                            setState(ParkingState.WAITING);
                            startWaitingGuard();

                            triggerFIFO();
                            if (fifoLock) {
                                Log.d("FIFO", "Skip trigger, masih lock");
                                return;
                            }

                        });
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                    }
                });
    }

    private void showParkingNotification(String nama) {
        String channelId = "PARKING_CHANNEL";
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    channelId,
                    "Smart Parking",
                    NotificationManager.IMPORTANCE_HIGH
            );
            manager.createNotificationChannel(channel);
        }
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        NotificationCompat.Builder builder =
                new NotificationCompat.Builder(this, channelId)
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Giliran Anda")
                        .setContentText(nama + ", silakan menuju portal sekarang")
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setDefaults(NotificationCompat.DEFAULT_ALL) // 🔔 suara + getar
                        .setContentIntent(pendingIntent)
                        .setAutoCancel(true);
        manager.notify(1, builder.build()); // 🔥 ID unik
    }

    private void tutupGate() {
        sendCommand("CLOSE:" + userId);
        dbRef.child("gate")
                .child("command")
                .setValue("CLOSE");
        historiRef.orderByChild("status").equalTo("Masuk").limitToFirst(1)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        for (DataSnapshot d : snapshot.getChildren()) {
                            d.getRef().child("waktu_keluar").setValue(getTime());
                            d.getRef().child("status").setValue("Selesai");
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                    }
                });
    }

    private void keluarParkir() {

        Log.d("DEBUG_EXIT", "activeHistoriId: " + activeHistoriId);

        if (activeHistoriId == null) {
            Toast.makeText(this, "Data parkir tidak ditemukan", Toast.LENGTH_SHORT).show();
            return;
        }

        isExiting = true;
        setState(ParkingState.EXITING);

        String waktuKeluar = getTime(); // 🔥 TAMBAHAN

        // ✅ UPDATE USER HISTORI
        historiRef.child(activeHistoriId).child("status").setValue("Keluar");
        dbRef.child("users")
                .child(userId)
                .child("parking_status")
                .setValue("idle");

        // ✅ UPDATE GLOBAL HISTORI
        DatabaseReference globalHistoriRef = FirebaseDatabase.getInstance()
                .getReference("SmartParking")
                .child("parkir_log")
                .child(activeHistoriId);

        globalHistoriRef.child("status").setValue("Keluar");
        globalHistoriRef.child("waktu_keluar").setValue(waktuKeluar);

        // 🔥 KIRIM KE ESP32 (tetap)
        sendCommand("OPEN_EXIT:" + userId + ":" + activeHistoriId + ":" + deviceId);

        Toast.makeText(this, "Silakan keluar parkir", Toast.LENGTH_SHORT).show();
    }

    private void prosesAntrianFIFO() {
        Log.d("FIFO", "RUN FIFO | deviceId=" + deviceId);
        synchronized (this) {
            if (fifoLock) return;
            fifoLock = true;
        }

        DatabaseReference queueRef = dbRef.child("queue");
        final AtomicReference<String> selectedHolder = new AtomicReference<>(null);

        queueRef.runTransaction(new Transaction.Handler() {

            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {

                if (deviceId == null) {
                    Log.e("FIFO", "deviceId NULL → skip FIFO");
                    return Transaction.success(currentData);
                }

                Object raw = currentData.getValue();
                if (!(raw instanceof Map)) {
                    return Transaction.success(currentData);
                }

                Map<String, Object> queue = (Map<String, Object>) raw;

                String selectedKey = null;
                long oldestTime = Long.MAX_VALUE;
                boolean hasProcessing = false;


                for (Map.Entry<String, Object> entry : queue.entrySet()) {
                    Log.d("FIFO", "QUEUE DIPILIH: " + selectedKey);

                    Map data = (Map) entry.getValue();
                    if (data == null) continue;

                    String status = (String) data.get("status");
                    String deviceQueue = (String) data.get("device_id");

                    if (deviceQueue == null) continue;
                    if (!deviceId.equals(deviceQueue)) continue;
                    Log.d("FIFO", "QUEUE DIPILIH: " + selectedKey);

                    if ("processing".equals(status)) {
                        hasProcessing = true;
                        break;
                    }

                    if ("waiting".equals(status)) {
                        Object timeObj = data.get("time");
                        long time = (timeObj instanceof Long)
                                ? (Long) timeObj
                                : Long.MAX_VALUE;

                        if (time < oldestTime) {
                            oldestTime = time;
                            selectedKey = entry.getKey();
                        }
                    }
                }

                if (hasProcessing) {
                    return Transaction.success(currentData);
                }

                if (selectedKey != null) {
                    Map selected = (Map) queue.get(selectedKey);
                    if (selected != null) {
                        selected.put("status", "processing");
                        selected.put("processingTime", System.currentTimeMillis());
                        queue.put(selectedKey, selected);
                        selectedHolder.set(selectedKey);
                    }
                }

                currentData.setValue(queue);
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                fifoLock = false;
                if (!committed || selectedHolder.get() == null) {
                    return;
                }

                final String queueId = selectedHolder.get(); // 🔥 FIX DI SINI
                Log.d("TEST_FIFO", "Selected queueId=" + queueId);

                Log.d("FIFO", "ON COMPLETE, queueId: " + queueId);

                DatabaseReference ref = dbRef.child("queue").child(queueId);

                ref.addListenerForSingleValueEvent(new ValueEventListener() {

                    @Override
                    public void onDataChange(@NonNull DataSnapshot d) {

                        String nama = d.child("user").getValue(String.class);

                        Log.d("FIFO_DEBUG", "DATA SNAPSHOT: " + d.getValue());

                        if (nama == null || nama.trim().isEmpty()) {
                            Log.e("FIFO_ERROR", "NAMA NULL / KOSONG → BATAL OPEN");

                            triggerFIFO();
                            if (fifoLock) {
                                Log.d("FIFO", "Skip trigger, masih lock");
                                return;
                            }
                            return;
                        }

                        Log.d("FIFO_DEBUG", "NAMA DAPAT: " + nama);

                        runOnUiThread(() -> {
                            setState(ParkingState.ENTERING);
                            showParkingNotification(nama);
                        });

                        new Handler(Looper.getMainLooper()).postDelayed(() -> {

                            String cmd = "OPEN:" + nama + ":" + queueId + ":" + deviceId;
                            Log.d("FLOW", "SIAP KIRIM OPEN");

                            Log.d("OPEN_CMD", "CMD: " + cmd);

                            sendCommand(cmd);
                            triggerFIFO();
                            if (fifoLock) {
                                Log.d("FIFO", "Skip trigger, masih lock");
                                return;
                            }
                            if (processedGateOpened.contains(queueId)) return;
                            Log.d("FLOW", "KIRIM OPEN KE ESP32");
                            Log.d("CMD", "KIRIM KE ESP32: " + cmd);

                        }, 300);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                    }
                });

                triggerFIFO();
                if (fifoLock) {
                    Log.d("FIFO", "Skip trigger, masih lock");
                    return;
                }
            }
        });
    }

    private void startWaitingGuard() {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {

            if (isState(ParkingState.WAITING)) {
                Log.e("WATCHDOG", "WAITING stuck → paksa FIFO ulang");

                triggerFIFO();
                if (fifoLock) {
                    Log.d("FIFO", "Skip trigger, masih lock");
                    return;
                }
            }

        }, 10000);
    }

    private void retryConnect() {
        isConnecting = false;

        if (!isAppActive || isDestroyed() || isFinishing()) return;
        if (isManualDisconnect) return;

        synchronized (this) {
            if (isConnected || isConnecting) return;
            if (!isConnected && deviceAddress != null) {
                connectBluetooth();
                if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
            }
        }

        if (retryCount >= MAX_RETRY) {
            Log.e("BT", "Retry habis");
            return;
        }

        retryCount++;

        long delay = Math.min(2000 + (retryCount * 2000), 10000);

        new Handler(Looper.getMainLooper()).postDelayed(() -> {

            if (!isConnected && !isConnecting && deviceAddress != null) {
                isConnecting = true; // 🔥 pindah ke sini
                connectBluetooth();
                if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
            }

        }, delay);
    }

    private int retryCount = 0;
    private final int MAX_RETRY = 5;

    private void startBluetoothReader(InputStream inputStream) {
        new Thread(() -> {

            byte[] buffer = new byte[1024];
            int bytes;

            while (isConnected && !Thread.currentThread().isInterrupted()) {

                try {
                    bytes = inputStream.read(buffer);

                    if (bytes > 0) {
                        String incoming = new String(buffer, 0, bytes);
                        messageBuffer.append(incoming);
                        if (messageBuffer.length() > 5000) {
                            messageBuffer.setLength(0);
                        }

                        int index;

                        while ((index = messageBuffer.indexOf("\n")) != -1) {
                            String completeMsg = messageBuffer.substring(0, index);
                            messageBuffer.delete(0, index + 1);

                            String finalMsg = completeMsg.trim();

                            runOnUiThread(() ->
                                    handleESP32Message(finalMsg)
                            );
                        }
                    }

                } catch (IOException e) {

                    isConnected = false;

                    runOnUiThread(() ->
                            setBluetoothState(BluetoothState.DISCONNECTED)
                    );

                    retryConnect();
                    if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
                    break;
                }
            }
        }).start();
    }

    private void processVehiclePassed(String queueId, String historiId, String deviceMsg) {
        Log.d("FLOW", "PROCESS VEHICLE PASSED");
        Log.d("FLOW", "queueId: " + queueId + ", historiId: " + historiId);


        if (deviceId == null || !deviceId.equals(deviceMsg)) {
            Log.e("FILTER", "DEVICE TIDAK SAMA!");
            Log.e("FILTER", "Expected: " + deviceId + ", Got: " + deviceMsg);
            return;
        }
        if (historiId == null || historiId.isEmpty()) {
            Log.e("ERROR", "historiId kosong di processVehiclePassed");
            return;
        }

        runOnUiThread(() -> {
            if (isState(ParkingState.ENTERING)) {
                setState(ParkingState.PARKED);
            } else if (isState(ParkingState.EXITING)) {
                setState(ParkingState.IDLE);
                processedGateOpened.clear();
            }
            btnGate.setEnabled(true);
            processedGateOpened.remove(queueId);
        });

        DatabaseReference queueRef = dbRef.child("queue").child(queueId);

        queueRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot d) {

                if (!d.exists()) return;

                Object raw = d.getValue();
                if (!(raw instanceof Map)) return;

                Map<String, Object> data = (Map<String, Object>) raw;

                if (data == null) return;

                data.put("status", "done");

                dbRef.child("queue_history")
                        .child(queueId)
                        .setValue(data);

                if (isExiting) {
                    Log.d("EXIT", "PROSES KELUAR PARKIR");

                    String waktuKeluar = getTime(); // 🔥 FIX WAJIB

                    historiRef.child(historiId)
                            .child("waktu_keluar")
                            .setValue(waktuKeluar);

                    historiRef.child(historiId)
                            .child("status")
                            .setValue("Selesai");

                    // 🔥 GLOBAL HISTORI
                    DatabaseReference globalHistoriRef = FirebaseDatabase.getInstance()
                            .getReference("SmartParking")
                            .child("parkir_log")
                            .child(historiId);

                    globalHistoriRef.child("waktu_keluar").setValue(waktuKeluar);
                    globalHistoriRef.child("status").setValue("Selesai");

                    isExiting = false;
                    retryTimeMap.remove(queueId);
                    retryMap.remove(queueId);

                    Log.d("FLOW", "KELUAR parkir selesai");
                }

                d.getRef().removeValue();

                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    prosesAntrianFIFO();
                }, 300);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e("FIREBASE", "Queue error", error.toException());
            }
        });
    }

    private void triggerFIFO() {
        new Handler(Looper.getMainLooper()).post(() -> {
            prosesAntrianFIFO();
        });
    }

    private void connectBluetooth() {

        synchronized (this) {
            if (isConnected || isConnecting) return;
            isConnecting = true;
        }

        retryCount = 0;

        // Permission Android 12+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {

            return;

        }
        setBluetoothState(BluetoothState.CONNECTING);
        new Thread(() -> {
            try {
                if (deviceAddress == null || deviceAddress.isEmpty()) {
                    Log.e("BT", "Device address null!");
                    return;
                }

                BluetoothDevice device = bluetoothAdapter.getRemoteDevice(deviceAddress);
                bluetoothSocket = device.createRfcommSocketToServiceRecord(MY_UUID);
                bluetoothSocket.connect();
                outputStream = bluetoothSocket.getOutputStream();
                InputStream inputStream = bluetoothSocket.getInputStream();

                // Start reader
                startBluetoothReader(inputStream);
                runOnUiThread(() -> {
                    isConnecting = false;
                    isConnected = true;
                    setBluetoothState(BluetoothState.CONNECTED);

                    if (!hasSentUser && namaUser != null) {
                        hasSentUser = true;
                        sendCommand("USER:" + namaUser);
                    }
                });
            } catch (Exception e) {
                isConnecting = false;
                runOnUiThread(() -> {
                    setBluetoothState(BluetoothState.DISCONNECTED);
                    Toast.makeText(this, "Gagal koneksi", Toast.LENGTH_SHORT).show();
                });
                retryConnect();
                if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
            }
        }).start();
    }


    private void disconnectBluetooth() {
        isConnected = false;
        messageBuffer.setLength(0);
        processedGateOpened.clear();
        processedVehiclePassed.clear();
        try {
            if (outputStream != null) outputStream.close();
            if (bluetoothSocket != null) bluetoothSocket.close();
        } catch (Exception ignored) {
        }
        setBluetoothState(BluetoothState.DISCONNECTED);
    }

    private void disconnectBluetooth(boolean manual) {
        isManualDisconnect = manual;
        isConnecting = false;
        try {
            if (outputStream != null) {
                outputStream.close();
                outputStream = null;
            }
            if (bluetoothSocket != null) {
                bluetoothSocket.close();
                bluetoothSocket = null;
            }
        } catch (IOException ignored) {
        }
        isConnected = false;
        hasShownConnectedPopup = false;
        hasSentUser = false;
        messageBuffer.setLength(0); // 🔥 FIX BUFFER NUMPUK
        if (manual) {
            retryCount = MAX_RETRY;
        } else {
            retryCount = 0;
        }
        etStatus.setText("Disconnected");
        btnConnect.setText("Connect Bluetooth");
        btnGate.setEnabled(false);
        setState(ParkingState.IDLE);

        if (indicatorBluetooth != null) {
            indicatorBluetooth.setBackgroundColor(
                    getResources().getColor(android.R.color.holo_red_dark)
            );
        }
    }

    private void sendCommand(String cmd) {
        Log.d("TEST_CMD", "KIRIM: " + cmd);
        if (cmd == null || cmd.isEmpty()) return;
        sendCommandWithRetry(cmd, 0);
    }

    private void sendCommandWithRetry(String cmd, int retryCount) {

        if (!isConnected || outputStream == null) {

            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                sendCommandWithRetry(cmd, retryCount + 1);
            }, 500);
            return;
        }
        if (retryCount > 3) {
            Log.e("BT", "Gagal kirim command: " + cmd);
            return;
        }

        if (isManualDisconnect) return;

        try {
            String fullCmd = cmd + "\n";
            outputStream.write(fullCmd.getBytes());
            outputStream.flush();
            Log.d("BT_SEND", "SEND: " + cmd);
            Log.d("BT_SEND", "SEND RAW: " + fullCmd);
        } catch (IOException e) {
            Log.e("BT", "Retry kirim: " + cmd);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                sendCommandWithRetry(cmd, retryCount + 1);
            }, 300);
        }
    }

    private void handleESP32Message(String msg) {

        if (deviceId == null) {
            Log.e("DEVICE", "DeviceId null, ignore message");
            return;
        }

        if (msg == null || msg.trim().isEmpty()) return;
        Log.e("ESP32_DEBUG", "TERIMA FINAL: [" + msg + "]");

        final String finalMsg = msg.trim(); // ✅ FIX UTAMA
        msg = finalMsg; // optional biar kode lama tetap jalan
        Log.d("ESP_FLOW", "RAW MSG MASUK: " + finalMsg);
        Log.d("RAW_BT", "MSG: " + msg);
        Log.d("ESP32_MSG", msg);
        // ================= ACK =================
        if (msg.startsWith("ACK:")) {
            Log.d("ESP32", "ACK diterima: " + msg);
        }
        // ================= STATUS =================
        else if (msg.equals("PONG")) {
            Log.d("ESP32", "Device aktif (PONG)");
        } else if (msg.equals("STATUS:GATE_OPEN")) {
            Toast.makeText(this, "Gate terbuka", Toast.LENGTH_SHORT).show();
        } else if (msg.equals("STATUS:IDLE")) {
            etStatus.setText("Idle");
        } else if (msg.equals("STATUS:WAITING_VEHICLE")) {
            runOnUiThread(() -> setState(ParkingState.ENTERING));
            etStatus.setText("Menunggu kendaraan...");
        } else if (msg.equals("STATUS:GATE_CLOSED")) {
            Toast.makeText(this, "Gate tertutup", Toast.LENGTH_SHORT).show();
        }
        // ================= GATE OPEN =================
        else if (msg.startsWith("GATE_OPENED:")) {
            Log.d("FLOW", "GATE_OPENED DITERIMA");
            Log.d("FLOW", "RAW: " + msg);

            setState(ParkingState.ENTERING);
            // 🔥 TIMEOUT ENTERING (ANTI ESP32 HANG)
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (isState(ParkingState.ENTERING)) {
                    setState(ParkingState.IDLE);
                    Log.e("TIMEOUT", "ENTERING terlalu lama -> reset IDLE");
                }
            }, 20000);

            String[] parts = msg.split(":", 4);
            Log.d("RAW_MSG", msg);
            if (parts.length < 4) {
                Log.e("ERROR", "Format message salah: " + msg);
                return;
            }
            String user = parts[1];
            String queueId = parts[2];
            if (queueId == null || queueId.isEmpty()) {
                Log.e("ERROR", "queueId kosong!");
                return;
            }
            if (user == null || user.isEmpty()) {
                Log.e("ERROR", "User kosong!");
                return;
            }
            // ✅ Anti duplicate lokal
            if (processedGateOpened.contains(queueId)) {
                Log.d("DUPLICATE", "Sudah diproses lokal, skip");
                return;
            }
            processedGateOpened.add(queueId);
            DatabaseReference queueRef = dbRef
                    .child("queue")
                    .child(queueId);
            Log.d("FLOW", "PARSED -> user: " + user + ", queueId: " + queueId);
            // ================================
            // 🔥 TRANSACTION GLOBAL LOCK
            // ================================
            queueRef.runTransaction(new Transaction.Handler() {
                @NonNull
                @Override
                public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                    Map data = (Map) currentData.getValue();

                    if (data == null) {
                        return Transaction.abort();
                    }

                    // 🔥 CEK apakah SUDAH ADA historiId
                    if (data.get("historiId") != null) {
                        return Transaction.abort(); // sudah diproses
                    }

                    // ✅ IZINKAN PROSES LANJUT
                    return Transaction.success(currentData);
                }

                @Override
                public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                    if (error != null) {
                        Log.e("FIREBASE", "Transaction error", error.toException());
                        return;
                    }
                    if (!committed) {
                        Log.d("DUPLICATE", "Sudah diproses device lain");
                        return;
                    }
                    // ================================
                    // 🔥 AMBIL DATA QUEUE
                    // ================================
                    queueRef.addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snap) {
                            if (!snap.exists()) {
                                Log.e("HISTORI", "Queue tidak ditemukan!");
                                return;
                            }
                            String namaFirebase = snap.child("user").getValue(String.class);
                            String uidFirebase = snap.child("uid").getValue(String.class);
                            String kendaraanFirebase = snap.child("kendaraan").getValue(String.class);
                            if (namaFirebase == null || uidFirebase == null) {
                                Log.e("HISTORI", "Data user tidak lengkap");
                                return;
                            }

                            // ================================
                            // 🔥 BUAT HISTORI GLOBAL
                            // ================================
                            DatabaseReference globalRef = FirebaseDatabase.getInstance()
                                    .getReference("SmartParking")
                                    .child("parkir_log")
                                    .push();
                            String globalId = globalRef.getKey();
                            if (globalId == null) {
                                Log.e("HISTORI", "Gagal generate globalId");
                                return;
                            }
                            Map<String, Object> data = new HashMap<>();
                            data.put("id", globalId);
                            data.put("user", namaFirebase);
                            data.put("uid", uidFirebase);
                            data.put("kendaraan", kendaraanFirebase);
                            data.put("queueId", queueId);
                            data.put("status", "Masuk");
                            data.put("waktu_masuk", getTime());
                            data.put("waktu_keluar", "");
                            // ================================
                            // 🔥 SIMPAN DATA (ATOMIC STYLE)
                            // ================================
                            Map<String, Object> updates = new HashMap<>();
                            updates.put("/SmartParking/parkir_log/" + globalId, data);
                            updates.put("/SmartParking/users/" + uidFirebase + "/histori_parkir/" + globalId, data);
                            updates.put("/SmartParking/queue/" + queueId + "/historiId", globalId);
                            Log.d("HISTORI_DEBUG", "SET historiId ke queue: " + queueId + " = " + globalId);
                            FirebaseDatabase.getInstance().getReference()
                                    .updateChildren(updates)
                                    .addOnSuccessListener(unused -> {

                                        // ✅ SET PARKING STATUS
                                        dbRef.child("users")
                                                .child(uidFirebase)
                                                .child("parking_status")
                                                .setValue("parked");

                                        Log.d("HISTORI", "Berhasil simpan histori");
                                        activeHistoriId = globalId;
                                        runOnUiThread(() -> {
                                            btnGate.setText("KELUAR PARKIR");
                                            Toast.makeText(MainActivity.this,
                                                    "User masuk: " + namaFirebase,
                                                    Toast.LENGTH_SHORT).show();
                                        });
                                    })
                                    .addOnFailureListener(e -> {
                                        Log.e("FIREBASE", "Gagal updateChildren", e);
                                    });
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.e("HISTORI", "Gagal ambil queue", error.toException());
                        }
                    });
                }
            });
        } else if (msg.equals("CONNECTED")) {

            runOnUiThread(() -> {
                etStatus.setText("Connected");
                btnConnect.setText("Disconnect Bluetooth");
                if (indicatorBluetooth != null) {
                    indicatorBluetooth.setBackgroundColor(
                            getResources().getColor(android.R.color.holo_green_dark)
                    );
                }
            });
            if (!hasSentUser && namaUser != null) {
                hasSentUser = true;
                sendCommand("USER:" + namaUser);
            }
        }

        // ================= KENDARAAN LEWAT =================
        else if (msg.startsWith("VEHICLE_PASSED:")) {

            Log.d("FLOW", "VEHICLE PASSED DITERIMA");
            Log.d("FLOW", "RAW: " + msg);


            String[] parts = msg.split(":", 4);
            if (parts.length < 4) {
                Log.e("ERROR", "Format VEHICLE_PASSED salah: " + msg);
                return;
            }

            String user = parts.length > 1 ? parts[1] : "";
            String id = parts.length > 2 ? parts[2] : ""; // bisa queueId atau historiId
            String deviceMsg = parts.length > 3 ? parts[3] : "";

            String queueId = id;
            final String finalQueueId = queueId;

            // 🔥 FIX: langsung ambil historiId tanpa bergantung activeHistoriId
            dbRef.child("queue").child(queueId)
                    .child("historiId")
                    .get()
                    .addOnSuccessListener(snapshot -> {
                        Log.d("TEST_VEHICLE", "historiId=" + " | queueId=" + queueId);
                        long now = System.currentTimeMillis();

                        String historiId = snapshot.getValue(String.class);

                        Integer retryObj = retryMap.get(queueId);
                        int retry = (retryObj != null) ? retryObj : 0;
                        Log.d("RETRY", "CEK historiId untuk queue: " + queueId + " = " + historiId);
                        Log.d("RETRY", "JUMLAH retry: " + retry);

                        if (historiId == null) {

                            if (retry > 5) {
                                Log.e("FLOW", "STOP retry, historiId tetap null");
                                return;
                            }


                            retryMap.put(queueId, retry + 1);
                            Log.w("RETRY", "historiId belum ada, retry ke-" + retry);

                            if (!retryTimeMap.containsKey(queueId)) {
                                retryTimeMap.put(queueId, now);
                            }

                            if (now - retryTimeMap.get(queueId) > 10000) {
                                Log.e("TIMEOUT", "HistoriId timeout");
                                retryTimeMap.remove(queueId);

                                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                                    handleESP32Message(finalMsg);
                                }, 800); // 🔥 kasih delay lebih lama

                                return;
                            }

                            return;
                        }

                        Log.d("FLOW", "HISTORI DAPAT: " + historiId);
                        retryMap.remove(queueId);

                        // ✅ lanjut proses TANPA activeHistoriId
                        processVehiclePassed(queueId, historiId, deviceMsg);
                        processedVehiclePassed.add(queueId);
                    });

            return;
        }


        else if (msg.startsWith("VEHICLE_EXITED:")) {

                Log.d("FLOW", "VEHICLE KELUAR");

                String[] parts = msg.split(":", 4);
                String historiId = parts.length > 2 ? parts[2] : "";
                String deviceMsg = parts.length > 3 ? parts[3] : "";

                if (parts.length < 3) {
                    Log.e("ERROR", "Format salah: " + msg);
                    return;
                }

                if (historiId == null || historiId.isEmpty()) {
                    Log.e("ERROR", "historiId kosong saat KELUAR");
                    return;
                }

                // 🔥 langsung proses keluar
                processVehicleExit(historiId, deviceMsg);

                return;
            }
        }


        private void processVehicleExit (String historiId, String deviceMsg){

            if (deviceId == null || !deviceId.equals(deviceMsg)) {
                Log.e("FILTER", "DEVICE TIDAK SAMA (EXIT)");
                return;
            }

            String waktuKeluar = getTime();

            // ✅ update histori user
            historiRef.child(historiId).child("waktu_keluar").setValue(waktuKeluar);
            historiRef.child(historiId).child("status").setValue("Selesai");
            dbRef.child("users")
                    .child(userId)
                    .child("parking_status")
                    .setValue("idle");

            // ✅ update global histori
            DatabaseReference globalHistoriRef = FirebaseDatabase.getInstance()
                    .getReference("SmartParking")
                    .child("parkir_log")
                    .child(historiId);

            globalHistoriRef.child("waktu_keluar").setValue(waktuKeluar);
            globalHistoriRef.child("status").setValue("Selesai");

            runOnUiThread(() -> {
                setState(ParkingState.IDLE);
                btnGate.setEnabled(true);
                Toast.makeText(this, "Kendaraan keluar", Toast.LENGTH_SHORT).show();
            });

            Log.d("FLOW", "KELUAR parkir selesai (FINAL)");
        }


        private void autoConnectUser () {
            String userId = FirebaseAuth.getInstance().getCurrentUser().getUid();
            Log.d("CHECK_UID", "UID: " + userId);
            DatabaseReference userRef = dbRef.child("users").child(userId);
            userRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    deviceId = snapshot.child("device_id").getValue(String.class);
                    if (deviceId == null || deviceId.trim().isEmpty()) {
                        Log.e("ERROR", "device_id kosong!");
                        Toast.makeText(MainActivity.this,
                                "Device belum diset",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    // 🔥 ambil dari devices
                    DatabaseReference deviceRef = dbRef.child("devices").child(deviceId);
                    deviceRef.addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot deviceSnap) {
                            String mac = deviceSnap.child("mac_device").getValue(String.class);
                            String parkingStatus = snapshot.child("parking_status").getValue(String.class);
                            if (mac == null || mac.isEmpty()) {
                                Log.e("BT_DEBUG", "MAC tidak ditemukan di devices");
                                return;
                            }
                            if (isConnected || isConnecting) {
                                return;
                            }

                            if ("parked".equals(parkingStatus)) {
                                setState(ParkingState.PARKED);
                            } else {
                                setState(ParkingState.IDLE);
                            }

                            deviceAddress = mac.trim().replace("-", ":").toUpperCase();
                            Log.d("BT_MAC", "MAC FINAL: " + deviceAddress);
                            Log.d("BT_DEBUG", "MAC: " + deviceAddress);
                            connectBluetooth();
                            if (bluetoothSocket != null && bluetoothSocket.isConnected()) return;
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                        }
                    });
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                }
            });
        }

        private void syncParkingStatusUI () {
            DatabaseReference ref = dbRef.child("users")
                    .child(userId)
                    .child("parking_status");

            ref.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    String status = snapshot.getValue(String.class);

                    if ("parked".equals(status)) {
                        setState(ParkingState.PARKED);
                    } else {
                        setState(ParkingState.IDLE);
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                }
            });
        }

        private String getTime () {
            return new SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss",
                    Locale.getDefault())
                    .format(new Date());
        }

        @Override
        public void onRequestPermissionsResult ( int requestCode,
        @NonNull String[] permissions,
        @NonNull int[] grantResults){
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
            if (requestCode == 100) {
                boolean granted = true;
                for (int result : grantResults) {
                    if (result != PackageManager.PERMISSION_GRANTED) {
                        granted = false;
                        break;
                    }
                }
                if (granted) {
                    startBluetooth(); // ✅ lanjut setelah diizinkan
                } else {
                    Toast.makeText(this,
                            "Permission Bluetooth ditolak",
                            Toast.LENGTH_SHORT).show();
                }
            }
        }

        @Override
        protected void onDestroy () {
            if (parkingQuery != null && parkingListener != null) {
                parkingQuery.removeEventListener(parkingListener);
            }

            pingHandler.removeCallbacksAndMessages(null);
            super.onDestroy();

            isManualDisconnect = true;
            retryCount = MAX_RETRY;
            isConnecting = false;

            disconnectBluetooth(true);
        }
        @Override
        protected void onPause () {
            super.onPause();
            isAppActive = false;

            if (parkingQuery != null && parkingListener != null) {
                parkingQuery.removeEventListener(parkingListener);
            }
        }
        @Override
        protected void onStop () {
            super.onStop();

            if (parkingQuery != null && parkingListener != null) {
                parkingQuery.removeEventListener(parkingListener);
            }
        }
        @Override
        protected void onResume () {
            if (parkingQuery != null && parkingListener != null) {
                parkingQuery.removeEventListener(parkingListener);
                parkingQuery.addValueEventListener(parkingListener);
            }
            processedGateOpened.clear();
            processedVehiclePassed.clear();
            syncParkingStatusUI();
            super.onResume();

            isExiting = false; // 🔥 reset setiap buka app
        }
    }