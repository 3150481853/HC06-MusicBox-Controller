package com.musicbox.bt;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 智能八音盒 手机控制端 v2.2
 * 主通道 BLE(GATT) FFE0/FFE1，写特征优先用「无响应写」+ 高连接优先级，保证按键跟手。
 */
public class MainActivity extends Activity {

    private static final String APP_VER = "v2.2";

    private static final UUID SPP_UUID  = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final UUID UUID_SVC  = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_CHR  = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final String[] NOTE_NAME = {
            "--", "C4", "D4", "E4", "F4", "G4", "A4", "B4",
            "C5", "D5", "E5", "F5", "G5", "A5", "B5", "C6"
    };
    private static final String[] NOTE_CN = {
            "休止", "Do", "Re", "Mi", "Fa", "Sol", "La", "Si",
            "Do^", "Re^", "Mi^", "Fa^", "Sol^", "La^", "Si^", "Do^^"
    };
    private static final int[]    LEN_VAL  = {1, 2, 4, 8, 16};
    private static final String[] LEN_NAME = {"16分", "八分", "四分", "二分", "全"};
    private static final String[] LEN_TAG  = {"", "/16", "/8", "/4", "/2", ""};

    private BluetoothAdapter mAdapter;
    private final ArrayList<BluetoothDevice> mDevices = new ArrayList<BluetoothDevice>();
    private ArrayAdapter<String> mDevAdapter;

    private Spinner  mSpDev;
    private TextView mStatus, mLog, mScore, mHint;
    private EditText mCmd;
    private LinearLayout mRoot;

    private BluetoothSocket mSocket;
    private OutputStream    mOut;
    private volatile boolean mConnected = false;

    /* BLE */
    private final android.os.Handler mUi = new android.os.Handler(android.os.Looper.getMainLooper());
    private BluetoothGatt mGatt;
    private BluetoothGattCharacteristic mBleTx;
    private BluetoothGattCharacteristic mBleRx;
    private volatile boolean mBleUsed = false;
    private boolean mBleBusy = false;
    private boolean mBleNoRsp = false;
    private final LinkedList<byte[]> mBleQueue = new LinkedList<byte[]>();
    private final StringBuilder mBleLine = new StringBuilder();

    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private final StringBuilder   mLogBuf = new StringBuilder();

    private final ArrayList<int[]> mSong = new ArrayList<int[]>();
    private int mLen16 = 4;
    private int mBright = 16;

    /* ======================= 生命周期 ======================= */

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mAdapter = BluetoothAdapter.getDefaultAdapter();
        buildUi();
        if (mAdapter == null) { setStatus("这台手机没有蓝牙"); return; }
        if (!mAdapter.isEnabled()) setStatus("蓝牙没打开，请先打开蓝牙");
        refreshDevices();
    }

    @Override
    protected void onDestroy() {
        disconnect();
        super.onDestroy();
    }

    /* ======================= 界面 ======================= */

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button mkBtn(String text, float size, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setTextSize(size);
        bt.setAllCaps(false);
        bt.setPadding(dp(2), dp(4), dp(2), dp(4));
        bt.setOnClickListener(l);
        return bt;
    }

    private LinearLayout mkRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private void addRow(LinearLayout row) {
        mRoot.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addCell(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(v, lp);
    }

    private TextView mkSection(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(15);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(Color.parseColor("#1565C0"));
        tv.setPadding(dp(2), dp(14), dp(2), dp(4));
        return tv;
    }

    private TextView mkHint(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(12);
        tv.setTextColor(Color.parseColor("#777777"));
        tv.setPadding(dp(2), dp(2), dp(2), dp(4));
        return tv;
    }

    private void buildUi() {
        mRoot = new LinearLayout(this);
        mRoot.setOrientation(LinearLayout.VERTICAL);
        mRoot.setPadding(dp(12), dp(10), dp(12), dp(16));

        TextView title = new TextView(this);
        title.setText("智能八音盒  " + APP_VER);
        title.setTextSize(21);
        title.setTypeface(null, Typeface.BOLD);
        mRoot.addView(title);

        mStatus = new TextView(this);
        mStatus.setTextSize(13);
        mStatus.setTextColor(Color.parseColor("#333333"));
        mStatus.setPadding(0, dp(4), 0, dp(6));
        mStatus.setText("还没连接");
        mRoot.addView(mStatus);

        LinearLayout drow = mkRow();
        mSpDev = new Spinner(this);
        mDevAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item,
                new ArrayList<String>());
        mDevAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpDev.setAdapter(mDevAdapter);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f);
        drow.addView(mSpDev, slp);
        addCell(drow, mkBtn("刷新", 13, new View.OnClickListener() {
            public void onClick(View v) { refreshDevices(); }
        }));
        addCell(drow, mkBtn("连接", 13, new View.OnClickListener() {
            public void onClick(View v) { connectSelected(); }
        }));
        addCell(drow, mkBtn("断开", 13, new View.OnClickListener() {
            public void onClick(View v) { disconnect(); }
        }));
        addRow(drow);

        /* ① 演奏 */
        mRoot.addView(mkSection("① 演奏 —— 手机当那 8 个按键"));
        mRoot.addView(mkHint("按一下响一下（K 指令）。已改成无响应写，连着快点按也不会排队"));
        addPlayPad(false);

        /* ② 编曲 */
        mRoot.addView(mkSection("② 编曲 —— 往曲子里加音符"));
        mRoot.addView(mkHint("先选时值，再点音符，每点一下追加到曲子末尾"));
        LinearLayout lenRow = mkRow();
        for (int i = 0; i < LEN_NAME.length; i++) {
            final int idx = i;
            addCell(lenRow, mkBtn(LEN_NAME[i], 13, new View.OnClickListener() {
                public void onClick(View v) { setLen(idx); }
            }));
        }
        addRow(lenRow);

        mHint = new TextView(this);
        mHint.setTextSize(12);
        mHint.setTextColor(Color.parseColor("#1565C0"));
        mHint.setPadding(dp(2), dp(2), dp(2), 0);
        mHint.setText("当前时值：四分");
        mRoot.addView(mHint);

        addPlayPad(true);

        mScore = new TextView(this);
        mScore.setTextSize(13);
        mScore.setPadding(dp(4), dp(6), dp(4), dp(6));
        mScore.setText("（还没加音符）");
        mRoot.addView(mScore);

        LinearLayout edRow = mkRow();
        addCell(edRow, mkBtn("删一个", 14, new View.OnClickListener() {
            public void onClick(View v) { popNote(); }
        }));
        addCell(edRow, mkBtn("清空", 14, new View.OnClickListener() {
            public void onClick(View v) {
                mSong.clear();
                refreshScore();
                send("C");
            }
        }));
        addCell(edRow, mkBtn("播放", 14, new View.OnClickListener() {
            public void onClick(View v) { send("R"); }
        }));
        addCell(edRow, mkBtn("停止", 14, new View.OnClickListener() {
            public void onClick(View v) { send("S"); }
        }));
        addRow(edRow);

        /* ③ 内置曲 */
        mRoot.addView(mkSection("③ 内置曲子"));
        LinearLayout preRow = mkRow();
        String[] pre = {"小星星", "两只老虎", "生日歌"};
        for (int i = 0; i < pre.length; i++) {
            final String cmd = "P" + (i + 1);
            addCell(preRow, mkBtn(pre[i], 14, new View.OnClickListener() {
                public void onClick(View v) { send(cmd); }
            }));
        }
        addRow(preRow);

        /* ④ 灯效 */
        mRoot.addView(mkSection("④ 流水灯"));
        LinearLayout ledRow = mkRow();
        String[] led = {"流水", "音条", "全亮", "全灭", "跟键"};
        for (int i = 0; i < led.length; i++) {
            final String cmd = "L" + i;
            addCell(ledRow, mkBtn(led[i], 14, new View.OnClickListener() {
                public void onClick(View v) { send(cmd); }
            }));
        }
        addRow(ledRow);

        LinearLayout briRow = mkRow();
        addCell(briRow, mkBtn("亮度 -", 14, new View.OnClickListener() {
            public void onClick(View v) {
                mBright = Math.max(0, mBright - 4);
                send("B" + mBright);
            }
        }));
        addCell(briRow, mkBtn("亮度 +", 14, new View.OnClickListener() {
            public void onClick(View v) {
                mBright = Math.min(32, mBright + 4);
                send("B" + mBright);
            }
        }));
        addCell(briRow, mkBtn("查询 ?", 14, new View.OnClickListener() {
            public void onClick(View v) { send("?"); }
        }));
        addRow(briRow);

        /* ⑤ 自定义指令 */
        mRoot.addView(mkSection("⑤ 自定义指令"));
        LinearLayout cmdRow = mkRow();
        mCmd = new EditText(this);
        mCmd.setHint("例如 T90 / B20 / A1,4");
        mCmd.setTextSize(14);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2.2f);
        cmdRow.addView(mCmd, clp);
        addCell(cmdRow, mkBtn("发送", 14, new View.OnClickListener() {
            public void onClick(View v) {
                Editable e = mCmd.getText();
                if (e == null) return;
                String s = e.toString().trim();
                if (s.length() == 0) return;
                send(s);
                mCmd.setText("");
            }
        }));
        addRow(cmdRow);

        /* 日志 */
        mRoot.addView(mkSection("日志（> 发出   < 收到）"));
        mLog = new TextView(this);
        mLog.setTextSize(11);
        mLog.setTypeface(Typeface.MONOSPACE);
        mLog.setBackgroundColor(Color.parseColor("#F5F5F5"));
        mLog.setPadding(dp(6), dp(6), dp(6), dp(6));
        mLog.setMovementMethod(new ScrollingMovementMethod());
        mRoot.addView(mLog, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));

        ScrollView sv = new ScrollView(this);
        sv.addView(mRoot);
        setContentView(sv);
    }

    private void addPlayPad(final boolean append) {
        for (int half = 0; half < 2; half++) {
            LinearLayout row = mkRow();
            for (int k = 0; k < 4; k++) {
                final int note = half * 4 + k + 1;
                Button bt = mkBtn(NOTE_CN[note], 18, new View.OnClickListener() {
                    public void onClick(View v) {
                        if (append) {
                            send("A" + note + "," + mLen16);
                            mSong.add(new int[]{note, mLen16});
                            refreshScore();
                        } else {
                            send("K" + note);
                        }
                    }
                });
                bt.setMinHeight(dp(append ? 44 : 58));
                addCell(row, bt);
            }
            addRow(row);
        }
    }

    private void setLen(int idx) {
        mLen16 = LEN_VAL[idx];
        mHint.setText("当前时值：" + LEN_NAME[idx]);
    }

    private void popNote() {
        if (mSong.isEmpty()) { setStatus("曲子里没有音符了"); return; }
        mSong.remove(mSong.size() - 1);
        refreshScore();
        send("D");
    }

    private void refreshScore() {
        if (mSong.isEmpty()) { mScore.setText("（还没加音符）"); return; }
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(mSong.size()).append(" 个音符：\n");
        for (int i = 0; i < mSong.size(); i++) {
            int[] n = mSong.get(i);
            sb.append(NOTE_NAME[n[0]]);
            int tag = 0;
            for (int t = 0; t < LEN_VAL.length; t++) if (LEN_VAL[t] == n[1]) tag = t;
            sb.append(LEN_TAG[tag]);
            sb.append(' ');
            if ((i + 1) % 8 == 0) sb.append('\n');
        }
        mScore.setText(sb.toString());
    }

    /* ======================= 设备 ======================= */

    private void refreshDevices() {
        if (mAdapter == null) return;
        mDevices.clear();
        mDevAdapter.clear();
        try {
            Set<BluetoothDevice> set = mAdapter.getBondedDevices();
            for (BluetoothDevice d : set) {
                mDevices.add(d);
                String nm = d.getName();
                mDevAdapter.add((nm == null ? "(无名)" : nm) + "  " + d.getAddress());
            }
        } catch (Exception e) {
            setStatus("读设备失败：" + msg(e));
        }
        mDevAdapter.notifyDataSetChanged();
        if (mDevices.isEmpty()) setStatus("没有已配对的蓝牙设备 —— 先去手机设置里配对");
        else setStatus("找到 " + mDevices.size() + " 个已配对设备");
    }

    /* ======================= 连接 ======================= */

    private void connectSelected() {
        int i = mSpDev.getSelectedItemPosition();
        if (i < 0 || i >= mDevices.size()) { setStatus("先选一个设备"); return; }
        final BluetoothDevice dev = mDevices.get(i);
        mBleUsed = false;
        mConnected = false;
        closeBle();
        closeQuiet(mSocket);
        mSocket = null;
        mOut = null;
        try { if (mAdapter.isDiscovering()) mAdapter.cancelDiscovery(); } catch (Exception ignored) { }
        setStatus("正在连接 " + dev.getName() + " …");
        logLine("> 先按 BLE(GATT) 连接");
        connectBle(dev);
        mUi.postDelayed(new Runnable() {
            public void run() {
                if (!mConnected) {
                    logLine("! BLE 8 秒没连上，改试经典蓝牙");
                    closeBle();
                    connectClassic();
                }
            }
        }, 8000);
    }

    private void connectBle(final BluetoothDevice dev) {
        try {
            mGatt = dev.connectGatt(this, false, new BluetoothGattCallback() {
                @Override
                public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        logLine("> GATT 已连上，发现服务…");
                        g.discoverServices();
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        logLine("! GATT 断开 status=" + status);
                        if (mBleUsed) { mBleUsed = false; mConnected = false; setStatus("BLE 已断开"); }
                    }
                }

                @Override
                public void onServicesDiscovered(BluetoothGatt g, int status) {
                    if (status != BluetoothGatt.GATT_SUCCESS) { logLine("! 服务发现失败 " + status); return; }
                    mBleTx = null;
                    mBleRx = null;
                    BluetoothGattService svc = g.getService(UUID_SVC);
                    if (svc != null) {
                        mBleTx = svc.getCharacteristic(UUID_CHR);
                        mBleRx = mBleTx;
                    }
                    if (mBleTx == null) {
                        for (BluetoothGattService s : g.getServices()) {
                            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                                int p = c.getProperties();
                                if (mBleTx == null && (p & (BluetoothGattCharacteristic.PROPERTY_WRITE
                                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) mBleTx = c;
                                if (mBleRx == null && (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                                        | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) mBleRx = c;
                            }
                        }
                    }
                    if (mBleTx == null) { logLine("! 找不到可写特征"); return; }

                    /* 关键：能让按键更跟手的两件事 */
                    mBleNoRsp = false;
                    if ((mBleTx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                        mBleTx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                        mBleNoRsp = true;
                    }
                    try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); } catch (Throwable ignored) { }
                    try { g.requestMtu(64); } catch (Throwable ignored) { }

                    logLine("> 写入特征 " + mBleTx.getUuid() + (mBleNoRsp ? "（无响应写）" : "（有响应写）"));
                    if (mBleRx != null) {
                        g.setCharacteristicNotification(mBleRx, true);
                        BluetoothGattDescriptor d = mBleRx.getDescriptor(UUID_CCCD);
                        if (d != null) {
                            int p = mBleRx.getProperties();
                            d.setValue((p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                    : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
                            g.writeDescriptor(d);
                        }
                    }
                    mBleUsed = true;
                    mConnected = true;
                    setStatus("已连接（BLE）：" + dev.getName());
                    logLine("> BLE 就绪，可以发指令了");
                }

                @Override
                public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                    byte[] v = c.getValue();
                    if (v == null || v.length == 0) return;
                    feedBle(v);
                }

                @Override
                public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                    mBleBusy = false;
                    mUi.post(new Runnable() { public void run() { nextBleWrite(); } });
                }
            });
        } catch (Throwable e) {
            logLine("! connectGatt 失败：" + msg(e));
        }
    }

    private void feedBle(byte[] v) {
        for (byte b : v) {
            char ch = (char) (b & 0xFF);
            if (ch == '\n' || ch == '\r') {
                if (mBleLine.length() > 0) {
                    String s = mBleLine.toString();
                    mBleLine.setLength(0);
                    logLine("< " + s);
                }
            } else {
                mBleLine.append(ch);
            }
        }
    }

    private void bleSend(String cmd) {
        mBleQueue.add((cmd + "\r\n").getBytes());
        nextBleWrite();
    }

    private void nextBleWrite() {
        if (mBleBusy || mGatt == null || mBleTx == null) return;
        byte[] d = mBleQueue.poll();
        if (d == null) return;
        mBleBusy = true;
        mBleTx.setValue(d);
        boolean ok;
        try {
            ok = mGatt.writeCharacteristic(mBleTx);
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) {
            mBleBusy = false;
            mUi.postDelayed(new Runnable() { public void run() { nextBleWrite(); } }, 60);
            return;
        }
        if (mBleNoRsp) {
            /* 无响应写：不等回调，8ms 后发下一条，按键几乎不排队 */
            mBleBusy = false;
            if (!mBleQueue.isEmpty()) {
                mUi.postDelayed(new Runnable() { public void run() { nextBleWrite(); } }, 8);
            }
        } else {
            /* 有响应写：留个 400ms 兜底，防止回调丢了卡住队列 */
            mUi.postDelayed(new Runnable() {
                public void run() {
                    if (mBleBusy) {
                        mBleBusy = false;
                        nextBleWrite();
                    }
                }
            }, 400);
        }
    }

    private void closeBle() {
        if (mGatt != null) {
            try { mGatt.disconnect(); } catch (Throwable ignored) { }
            try { mGatt.close(); } catch (Throwable ignored) { }
        }
        mGatt = null;
        mBleTx = null;
        mBleRx = null;
        mBleUsed = false;
        mBleBusy = false;
        mBleNoRsp = false;
        mBleQueue.clear();
        mBleLine.setLength(0);
    }

    private void connectClassic() {
        setStatus("正在用经典蓝牙连接…");
        mExec.execute(new Runnable() {
            public void run() {
                int i = mSpDev.getSelectedItemPosition();
                if (i < 0 || i >= mDevices.size()) { setStatus("先选一个设备"); return; }
                BluetoothDevice dev = mDevices.get(i);
                sleepQuiet(600);
                BluetoothSocket sock = null;
                try {
                    sock = dev.createRfcommSocketToServiceRecord(SPP_UUID);
                    sock.connect();
                } catch (Throwable e1) {
                    logLine("! SPP 失败：" + msg(e1));
                    try {
                        java.lang.reflect.Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
                        sock = (BluetoothSocket) m.invoke(dev, 1);
                        sock.connect();
                    } catch (Throwable e2) {
                        logLine("! 通道1 失败：" + msg(e2));
                        setStatus("连接失败，这个模块可能只支持 BLE");
                        return;
                    }
                }
                try {
                    mSocket = sock;
                    mOut = sock.getOutputStream();
                    mConnected = true;
                    setStatus("已连接（经典蓝牙）：" + dev.getName());
                    startReader(sock.getInputStream());
                } catch (Throwable e) {
                    setStatus("连接失败：" + msg(e));
                }
            }
        });
    }

    private static String msg(Throwable e) {
        String s = e.getMessage();
        return (s == null || s.length() == 0) ? e.toString() : s;
    }

    private static void closeQuiet(BluetoothSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Exception ignored) { }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private void disconnect() {
        closeBle();
        mConnected = false;
        try { if (mSocket != null) mSocket.close(); } catch (IOException ignored) { }
        mSocket = null;
        mOut = null;
        setStatus("已断开");
    }

    private void startReader(final InputStream in) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[256];
                StringBuilder line = new StringBuilder();
                try {
                    while (mConnected && mSocket != null) {
                        int n = in.read(buf);
                        if (n <= 0) continue;
                        for (int i = 0; i < n; i++) {
                            char c = (char) (buf[i] & 0xFF);
                            if (c == '\n' || c == '\r') {
                                if (line.length() > 0) {
                                    logLine("< " + line);
                                    line.setLength(0);
                                }
                            } else {
                                line.append(c);
                            }
                        }
                    }
                } catch (Throwable ignored) { }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /* ======================= 发送 / 日志 ======================= */

    private void send(final String cmd) {
        if (mBleUsed) {
            if (!mConnected) { setStatus("还没连上模块"); return; }
            logLine("> " + cmd.trim());
            bleSend(cmd);
            return;
        }
        if (!mConnected || mOut == null) {
            setStatus("还没连上模块——先点「连接」");
            return;
        }
        final byte[] data = (cmd + "\r\n").getBytes();
        mExec.execute(new Runnable() {
            public void run() {
                try {
                    mOut.write(data);
                    mOut.flush();
                    logLine("> " + cmd.trim());
                } catch (IOException e) {
                    mConnected = false;
                    setStatus("发送失败：" + e.getMessage());
                }
            }
        });
    }

    private void logLine(final String s) {
        runOnUiThread(new Runnable() {
            public void run() {
                mLogBuf.append(s).append('\n');
                if (mLogBuf.length() > 2000) mLogBuf.delete(0, mLogBuf.length() - 2000);
                mLog.setText(mLogBuf);
            }
        });
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() {
            public void run() { mStatus.setText(s); }
        });
    }
}
