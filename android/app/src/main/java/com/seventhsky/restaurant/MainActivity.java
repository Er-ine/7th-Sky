package com.seventhsky.restaurant;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(android.os.Bundle savedInstanceState) {
        registerPlugin(OwnerAlarmPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
