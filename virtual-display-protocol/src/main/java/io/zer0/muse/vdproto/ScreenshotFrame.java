package io.zer0.muse.vdproto;

import android.os.Parcel;
import android.os.Parcelable;

/** JPEG plus the original frame and input coordinate dimensions. */
public final class ScreenshotFrame implements Parcelable {
    public final byte[] jpeg;
    public final long timestampNanos;
    public final boolean fromCache;
    public final int physicalWidth;
    public final int physicalHeight;
    public final int logicalWidth;
    public final int logicalHeight;
    public final int encodedWidth;
    public final int encodedHeight;

    public ScreenshotFrame(byte[] jpeg, long timestampNanos, boolean fromCache,
                           int physicalWidth, int physicalHeight, int logicalWidth, int logicalHeight,
                           int encodedWidth, int encodedHeight) {
        this.jpeg = jpeg;
        this.timestampNanos = timestampNanos;
        this.fromCache = fromCache;
        this.physicalWidth = physicalWidth;
        this.physicalHeight = physicalHeight;
        this.logicalWidth = logicalWidth;
        this.logicalHeight = logicalHeight;
        this.encodedWidth = encodedWidth;
        this.encodedHeight = encodedHeight;
    }

    public ScreenshotFrame cached() {
        return new ScreenshotFrame(jpeg, timestampNanos, true, physicalWidth, physicalHeight,
                logicalWidth, logicalHeight, encodedWidth, encodedHeight);
    }

    private ScreenshotFrame(Parcel in) {
        this(in.createByteArray(), in.readLong(), in.readByte() != 0, in.readInt(), in.readInt(),
                in.readInt(), in.readInt(), in.readInt(), in.readInt());
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeByteArray(jpeg);
        dest.writeLong(timestampNanos);
        dest.writeByte(fromCache ? (byte) 1 : (byte) 0);
        dest.writeInt(physicalWidth);
        dest.writeInt(physicalHeight);
        dest.writeInt(logicalWidth);
        dest.writeInt(logicalHeight);
        dest.writeInt(encodedWidth);
        dest.writeInt(encodedHeight);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<ScreenshotFrame> CREATOR = new Creator<ScreenshotFrame>() {
        @Override
        public ScreenshotFrame createFromParcel(Parcel in) {
            return new ScreenshotFrame(in);
        }

        @Override
        public ScreenshotFrame[] newArray(int size) {
            return new ScreenshotFrame[size];
        }
    };
}
