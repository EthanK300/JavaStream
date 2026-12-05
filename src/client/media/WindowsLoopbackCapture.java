package client.media;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Captures the default Windows render endpoint through WASAPI loopback.
 * The small in-process C# bridge uses Windows PowerShell's built-in compiler.
 * Its stdout is binary WAV, connected directly to FFmpeg by Java.
 */
final class WindowsLoopbackCapture implements AutoCloseable {
    private final Process process;
    private final byte[] header;
    private final long startedNanos;
    private volatile boolean closed;
    private Thread pipe;

    WindowsLoopbackCapture() throws IOException {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            throw new IOException("live screen sharing currently requires a Windows streamer");
        }
        process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-STA",
                "-Command", "$ErrorActionPreference='Stop';"
                + "Add-Type -TypeDefinition ([Console]::In.ReadToEnd());"
                + "[JavaStreamLoopback]::Capture()")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            process.getOutputStream().write(SOURCE.getBytes(StandardCharsets.US_ASCII));
            process.getOutputStream().close();
            CompletableFuture<byte[]> ready = CompletableFuture.supplyAsync(() -> {
                try {
                    return readHeader(process.getInputStream());
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            });
            header = ready.get(15, TimeUnit.SECONDS);
            startedNanos = System.nanoTime();
        } catch (Exception ex) {
            close();
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("could not start Windows system audio capture", ex);
        }
    }

    long startedNanos() {
        return startedNanos;
    }

    void pipeTo(Process decoder) {
        pipe = new Thread(() -> {
            try (var output = decoder.getOutputStream()) {
                output.write(header);
                process.getInputStream().transferTo(output);
            } catch (IOException ex) {
                if (!closed) {
                    System.err.println("[screen] system audio pipe stopped: " + ex.getMessage());
                }
            }
        }, "system-audio-pipe");
        pipe.setDaemon(true);
        pipe.start();
    }

    private static byte[] readHeader(InputStream input) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        byte[] riff = input.readNBytes(12);
        if (riff.length != 12 || !new String(riff, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")) {
            throw new IOException("Windows audio capture did not produce a WAV header");
        }
        header.write(riff);
        while (header.size() < 4096) {
            byte[] chunk = input.readNBytes(8);
            if (chunk.length != 8) {
                throw new IOException("incomplete system audio header");
            }
            header.write(chunk);
            if (new String(chunk, 0, 4, StandardCharsets.US_ASCII).equals("data")) {
                return header.toByteArray();
            }
            int size = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (size < 0 || size > 2048) {
                throw new IOException("invalid system audio format header");
            }
            byte[] format = input.readNBytes(size + (size & 1));
            if (format.length != size + (size & 1)) {
                throw new IOException("incomplete system audio format");
            }
            header.write(format);
        }
        throw new IOException("system audio header too large");
    }

    @Override
    public void close() {
        closed = true;
        process.destroyForcibly();
        if (pipe != null) {
            pipe.interrupt();
        }
    }

    // COM method order matches the Windows SDK interfaces. PreserveSig keeps
    // HRESULT handling explicit, including capture buffers that contain silence.
    private static final String SOURCE = """
            using System;
            using System.Diagnostics;
            using System.IO;
            using System.Runtime.InteropServices;
            using System.Threading;

            public static class JavaStreamLoopback {
                [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
                class EnumeratorClass {}
                [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"),
                 InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
                interface Enumerator {
                    [PreserveSig] int EnumAudioEndpoints(int flow, uint state, out IntPtr devices);
                    [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out Device device);
                    [PreserveSig] int GetDevice(string id, out Device device);
                    [PreserveSig] int RegisterEndpointNotificationCallback(IntPtr callback);
                    [PreserveSig] int UnregisterEndpointNotificationCallback(IntPtr callback);
                }
                [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"),
                 InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
                interface Device {
                    [PreserveSig] int Activate(ref Guid iid, uint context, IntPtr parameters,
                        [MarshalAs(UnmanagedType.IUnknown)] out object result);
                    [PreserveSig] int OpenPropertyStore(uint access, out IntPtr properties);
                    [PreserveSig] int GetId(out IntPtr id);
                    [PreserveSig] int GetState(out uint state);
                }
                [ComImport, Guid("1CB9AD4C-DBFA-4C32-B178-C2F568A703B2"),
                 InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
                interface AudioClient {
                    [PreserveSig] int Initialize(int mode, uint flags, long duration,
                        long period, IntPtr format, ref Guid session);
                    [PreserveSig] int GetBufferSize(out uint frames);
                    [PreserveSig] int GetStreamLatency(out long latency);
                    [PreserveSig] int GetCurrentPadding(out uint frames);
                    [PreserveSig] int IsFormatSupported(int mode, IntPtr format, out IntPtr closest);
                    [PreserveSig] int GetMixFormat(out IntPtr format);
                    [PreserveSig] int GetDevicePeriod(out long normal, out long minimum);
                    [PreserveSig] int Start();
                    [PreserveSig] int Stop();
                    [PreserveSig] int Reset();
                    [PreserveSig] int SetEventHandle(IntPtr handle);
                    [PreserveSig] int GetService(ref Guid iid,
                        [MarshalAs(UnmanagedType.IUnknown)] out object result);
                }
                [ComImport, Guid("C8ADBD64-E71E-48A0-A4DE-185C395CD317"),
                 InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
                interface CaptureClient {
                    [PreserveSig] int GetBuffer(out IntPtr data, out uint frames, out uint flags,
                        out ulong devicePosition, out ulong qpcPosition);
                    [PreserveSig] int ReleaseBuffer(uint frames);
                    [PreserveSig] int GetNextPacketSize(out uint frames);
                }
                static void Check(int result) {
                    if (result < 0) Marshal.ThrowExceptionForHR(result);
                }
                static long Clock100ns() {
                    return (long)(Stopwatch.GetTimestamp() * (10000000.0 / Stopwatch.Frequency));
                }
                static void Silence(Stream output, long frames, int alignment, int rate) {
                    byte[] zero = new byte[Math.Max(1, rate / 100) * alignment];
                    while (frames > 0) {
                        int count = (int)Math.Min(frames, zero.Length / alignment);
                        output.Write(zero, 0, count * alignment);
                        frames -= count;
                    }
                }
                public static void Capture() {
                    Enumerator enumerator = null;
                    Device device = null;
                    AudioClient client = null;
                    CaptureClient capture = null;
                    IntPtr format = IntPtr.Zero;
                    try {
                        enumerator = (Enumerator)new EnumeratorClass();
                        Check(enumerator.GetDefaultAudioEndpoint(0, 0, out device));
                        object activated;
                        Guid audioId = typeof(AudioClient).GUID;
                        Check(device.Activate(ref audioId, 23, IntPtr.Zero, out activated));
                        client = (AudioClient)activated;
                        Check(client.GetMixFormat(out format));
                        int rate = Marshal.ReadInt32(format, 4);
                        int alignment = (ushort)Marshal.ReadInt16(format, 12);
                        int size = 18 + (ushort)Marshal.ReadInt16(format, 16);
                        byte[] waveFormat = new byte[size];
                        Marshal.Copy(format, waveFormat, 0, size);
                        Guid session = Guid.Empty;
                        Check(client.Initialize(0, 0x00020000, 1000000, 0, format, ref session));
                        object service;
                        Guid captureId = typeof(CaptureClient).GUID;
                        Check(client.GetService(ref captureId, out service));
                        capture = (CaptureClient)service;
                        long start = Clock100ns();
                        Check(client.Start());
                        Stream output = Console.OpenStandardOutput();
                        BinaryWriter writer = new BinaryWriter(output);
                        writer.Write(System.Text.Encoding.ASCII.GetBytes("RIFF"));
                        writer.Write(uint.MaxValue);
                        writer.Write(System.Text.Encoding.ASCII.GetBytes("WAVEfmt "));
                        writer.Write(size);
                        writer.Write(waveFormat);
                        if ((size & 1) != 0) writer.Write((byte)0);
                        writer.Write(System.Text.Encoding.ASCII.GetBytes("data"));
                        writer.Write(uint.MaxValue);
                        writer.Flush();
                        long writtenFrames = 0;
                        while (true) {
                            uint available;
                            Check(capture.GetNextPacketSize(out available));
                            while (available > 0) {
                                IntPtr data;
                                uint frames, flags;
                                ulong position, qpc;
                                Check(capture.GetBuffer(out data, out frames, out flags, out position, out qpc));
                                try {
                                    long packetStart = (flags & 4) != 0 ? writtenFrames
                                        : Math.Max(0, (long)Math.Round(((long)qpc - start) * (rate / 10000000.0)));
                                    if (packetStart > writtenFrames) {
                                        Silence(output, packetStart - writtenFrames, alignment, rate);
                                        writtenFrames = packetStart;
                                    }
                                    int skip = (int)Math.Min((long)frames,
                                        Math.Max(0, writtenFrames - packetStart));
                                    int count = ((int)frames - skip) * alignment;
                                    if (count > 0) {
                                        byte[] bytes = new byte[count];
                                        if ((flags & 2) == 0) {
                                            Marshal.Copy(IntPtr.Add(data, skip * alignment), bytes, 0, count);
                                        }
                                        output.Write(bytes, 0, count);
                                        writtenFrames += (int)frames - skip;
                                    }
                                } finally {
                                    Check(capture.ReleaseBuffer(frames));
                                }
                                Check(capture.GetNextPacketSize(out available));
                            }
                            // Keep the timeline moving even when Windows emits no
                            // loopback packets because every application is silent.
                            long elapsed = (Clock100ns() - start) * rate / 10000000;
                            long through = Math.Max(0, elapsed - rate / 10);
                            if (through > writtenFrames) {
                                Silence(output, through - writtenFrames, alignment, rate);
                                writtenFrames = through;
                            }
                            output.Flush();
                            Thread.Sleep(5);
                        }
                    } finally {
                        if (client != null) client.Stop();
                        if (format != IntPtr.Zero) Marshal.FreeCoTaskMem(format);
                        if (capture != null) Marshal.ReleaseComObject(capture);
                        if (client != null) Marshal.ReleaseComObject(client);
                        if (device != null) Marshal.ReleaseComObject(device);
                        if (enumerator != null) Marshal.ReleaseComObject(enumerator);
                    }
                }
            }
            """;
}
