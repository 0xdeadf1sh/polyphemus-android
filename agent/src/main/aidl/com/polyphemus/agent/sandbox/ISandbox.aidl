package com.polyphemus.agent.sandbox;

import android.os.ParcelFileDescriptor;

interface ISandbox {
    /** Makes the copy what the JSON in the pipe says, reusing kept rows; null, or why it failed. */
    String load(in ParcelFileDescriptor tables);

    String query(String sql, int maxRows);

    String run(String code);
}
