/*
 * Pre-generated from IRemoteCmdImterface.aidl using the exact Android AIDL Binder wire format.
 * Eliminates reliance on the host `aidl` binary (which fails on ARM64 Termux with x86_64 SDK build-tools).
 */
package com.termux.x11;

public interface IRemoteCmdImterface extends android.os.IInterface {
    public static final java.lang.String DESCRIPTOR = "com.termux.x11.IRemoteCmdImterface";

    public static class Default implements com.termux.x11.IRemoteCmdImterface {
        @Override
        public void exit(int code, java.lang.String output) throws android.os.RemoteException {
        }

        @Override
        public android.os.IBinder asBinder() {
            return null;
        }
    }

    public static abstract class Stub extends android.os.Binder implements com.termux.x11.IRemoteCmdImterface {
        static final int TRANSACTION_exit = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);

        public Stub() {
            this.attachInterface(this, DESCRIPTOR);
        }

        public static com.termux.x11.IRemoteCmdImterface asInterface(android.os.IBinder obj) {
            if (obj == null) {
                return null;
            }
            android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
            if ((iin != null) && (iin instanceof com.termux.x11.IRemoteCmdImterface)) {
                return ((com.termux.x11.IRemoteCmdImterface) iin);
            }
            return new com.termux.x11.IRemoteCmdImterface.Stub.Proxy(obj);
        }

        @Override
        public android.os.IBinder asBinder() {
            return this;
        }

        @Override
        public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
            java.lang.String descriptor = DESCRIPTOR;
            if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
                data.enforceInterface(descriptor);
            }
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(descriptor);
                return true;
            }
            switch (code) {
                case TRANSACTION_exit: {
                    int _arg0 = data.readInt();
                    java.lang.String _arg1 = data.readString();
                    this.exit(_arg0, _arg1);
                    reply.writeNoException();
                    break;
                }
                default: {
                    return super.onTransact(code, data, reply, flags);
                }
            }
            return true;
        }

        private static class Proxy implements com.termux.x11.IRemoteCmdImterface {
            private final android.os.IBinder mRemote;

            Proxy(android.os.IBinder remote) {
                mRemote = remote;
            }

            @Override
            public android.os.IBinder asBinder() {
                return mRemote;
            }

            public java.lang.String getInterfaceDescriptor() {
                return DESCRIPTOR;
            }

            @Override
            public void exit(int code, java.lang.String output) throws android.os.RemoteException {
                android.os.Parcel _data = android.os.Parcel.obtain();
                android.os.Parcel _reply = android.os.Parcel.obtain();
                try {
                    _data.writeInterfaceToken(DESCRIPTOR);
                    _data.writeInt(code);
                    _data.writeString(output);
                    mRemote.transact(Stub.TRANSACTION_exit, _data, _reply, 0);
                    _reply.readException();
                } finally {
                    _reply.recycle();
                    _data.recycle();
                }
            }
        }
    }

    public void exit(int code, java.lang.String output) throws android.os.RemoteException;
}
