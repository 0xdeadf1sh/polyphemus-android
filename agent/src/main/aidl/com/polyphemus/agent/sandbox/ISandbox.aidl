package com.polyphemus.agent.sandbox;

import android.os.ParcelFileDescriptor;

interface ISandbox {
    /** Replaces the loaded tables with the JSON read from the pipe; null on success, else why not. */
    String load(in ParcelFileDescriptor tables);

    String query(String sql, int maxRows);

    String run(String code);
}
