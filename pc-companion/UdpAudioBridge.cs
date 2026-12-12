using System;
using System.Buffers.Binary;
using System.Collections.Generic;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace NoMicNoWorriesPC;

public sealed class AudioDeviceItem
{
    public string Id { get; init; } = "";
    public string Name { get; init; } = "";
    public bool IsVbCable => Name.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase)
                             || Name.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase);

    public override string ToString() => Name;
}

public sealed class BridgeTelemetry
{
    public bool IsRunning { get; init; }
    public bool IsPhoneConnected { get; init; }
    public string PhoneEndpoint { get; init; } = "";
    public string Protocol { get; init; } = "STANDBY";
    public int SampleRateHz { get; init; } = 48000;
    public int Channels { get; init; } = 0;
    public string FormatLabel { get; init; } = "";
    public long PacketsReceived { get; init; }
    public string? LastError { get; init; }
}

/// <summary>
/// High-priority UDP audio bridge supporting RMIC v1 (1..4ch 16/24/32f) and VBAN packets.
/// Replies NOMIC_ACK every 2.5s so the Android auto-shutdown watchdog knows the PC is connected.
/// Routes processed float32 stereo audio to VB-Cable / WASAPI Output + optional headphone monitor.
/// </summary>
public sealed class UdpAudioBridge : IDisposable
{
    private static readonly byte[] AckBytes = Encoding.ASCII.GetBytes("NOMIC_ACK");
    private static readonly int[] VbanSampleRates =
    {
        6000, 12000, 24000, 48000, 96000, 192000, 384000,
        8000, 16000, 32000, 64000, 128000, 256000, 512000,
        11025, 22050, 44100, 88200, 176400, 352800, 705600
    };

    private readonly StudioDspEngine _dsp;
    private readonly object _audioLock = new();

    private UdpClient? _udp;
    private Thread? _rxThread;
    private volatile bool _running;

    private WasapiOut? _primaryOut;
    private BufferedWaveProvider? _primaryBuffer;
    private WasapiOut? _monitorOut;
    private BufferedWaveProvider? _monitorBuffer;

    private string? _primaryDeviceId;
    private string? _monitorDeviceId;
    private int _activeSampleRate = 48000;
    private int _activeChannels;
    private string _activeFormat = "";
    private string _activeProtocol = "STANDBY";
    private string _lastPhoneEndpoint = "";
    private long _lastPacketTicks;
    private long _packetsReceived;
    private string? _lastError;

    // Reusable decode & output scratch buffers (zero GC in audio loop)
    private float[] _decodeBuf = new float[4096 * 4];
    private float[] _stereoFloatBuf = new float[4096 * 2];
    private byte[] _stereoByteBuf = new byte[4096 * 2 * 4];

    public UdpAudioBridge(StudioDspEngine dsp)
    {
        _dsp = dsp;
    }

    public static List<AudioDeviceItem> GetOutputDevices()
    {
        var list = new List<AudioDeviceItem>();
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            foreach (var dev in enumerator.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
            {
                using (dev)
                {
                    list.Add(new AudioDeviceItem { Id = dev.ID, Name = dev.FriendlyName });
                }
            }
        }
        catch
        {
            // Ignore enumeration failure if no audio devices exist
        }
        return list;
    }

    public void Start(int port, string? primaryDeviceId, string? monitorDeviceId)
    {
        Stop();

        _primaryDeviceId = primaryDeviceId;
        _monitorDeviceId = monitorDeviceId;
        _lastError = null;
        _packetsReceived = 0;
        _lastPacketTicks = 0;
        _activeChannels = 0;
        _activeProtocol = "LISTENING";
        _lastPhoneEndpoint = "";

        try
        {
            _udp = new UdpClient();
            _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udp.Client.ReceiveBufferSize = 1024 * 1024;
            _udp.Client.ReceiveTimeout = 250;
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, port));

            RebuildOutputsLocked(_activeSampleRate);

            _running = true;
            _rxThread = new Thread(ReceiveLoop)
            {
                Name = "NoMic-UDP-DSP",
                IsBackground = true,
                Priority = ThreadPriority.AboveNormal
            };
            _rxThread.Start();
        }
        catch (Exception ex)
        {
            _lastError = ex.Message;
            Stop();
            throw;
        }
    }

    public void UpdateDevices(string? primaryDeviceId, string? monitorDeviceId)
    {
        lock (_audioLock)
        {
            _primaryDeviceId = primaryDeviceId;
            _monitorDeviceId = monitorDeviceId;
            if (_running)
            {
                RebuildOutputsLocked(_activeSampleRate);
            }
        }
    }

    public void Stop()
    {
        _running = false;
        try { _udp?.Close(); } catch { }
        try { _udp?.Dispose(); } catch { }
        _udp = null;

        if (_rxThread is { IsAlive: true })
        {
            _rxThread.Join(500);
        }
        _rxThread = null;

        lock (_audioLock)
        {
            DisposeOutputsLocked();
        }
        _activeProtocol = "STANDBY";
        _activeChannels = 0;
        _dsp.Reset();
    }

    public BridgeTelemetry GetTelemetry()
    {
        long now = Environment.TickCount64;
        long last = Interlocked.Read(ref _lastPacketTicks);
        bool connected = _running && last > 0 && (now - last) < 2500;
        return new BridgeTelemetry
        {
            IsRunning = _running,
            IsPhoneConnected = connected,
            PhoneEndpoint = connected ? _lastPhoneEndpoint : "",
            Protocol = connected ? _activeProtocol : (_running ? "WAITING FOR PHONE" : "STANDBY"),
            SampleRateHz = _activeSampleRate,
            Channels = connected ? _activeChannels : 0,
            FormatLabel = connected ? _activeFormat : "",
            PacketsReceived = Interlocked.Read(ref _packetsReceived),
            LastError = _lastError
        };
    }

    private void ReceiveLoop()
    {
        var remoteEp = new IPEndPoint(IPAddress.Any, 0);
        long lastAckTick = 0;

        while (_running)
        {
            byte[] packet;
            try
            {
                if (_udp == null) break;
                packet = _udp.Receive(ref remoteEp);
            }
            catch (SocketException se) when (se.SocketErrorCode == SocketError.TimedOut)
            {
                continue;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch (SocketException)
            {
                if (!_running) break;
                continue;
            }

            if (packet.Length < 24) continue;

            int sr = 0;
            int ch = 0;
            int frames = 0;
            string fmt = "";
            string proto = "";

            // Check RMIC v1 header
            if (packet[0] == (byte)'R' && packet[1] == (byte)'M' && packet[2] == (byte)'I' && packet[3] == (byte)'C')
            {
                byte channels = packet[5];
                byte fmtCode = packet[6];
                sr = (int)BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(8, 4));
                int spf = BinaryPrimitives.ReadUInt16LittleEndian(packet.AsSpan(12, 2));

                if (channels < 1 || channels > 4 || sr < 16000 || sr > 96000 || spf <= 0) continue;

                ch = channels;
                proto = "RMIC";
                var payload = packet.AsSpan(24);
                frames = DecodePcmPayload(payload, ch, fmtCode, spf, out fmt);
            }
            // Also accept VBAN packets seamlessly
            else if (packet.Length >= 28 && packet[0] == (byte)'V' && packet[1] == (byte)'B' && packet[2] == (byte)'A' && packet[3] == (byte)'N')
            {
                int srIdx = packet[4] & 0x1F;
                int subProto = packet[4] & 0xE0;
                if (subProto != 0 || srIdx >= VbanSampleRates.Length) continue;

                sr = VbanSampleRates[srIdx];
                int spf = packet[5] + 1;
                ch = Math.Clamp(packet[6] + 1, 1, 4);
                int dataFmt = packet[7] & 0x07;
                byte fmtCode = dataFmt switch
                {
                    1 => 1, // Int16
                    2 => 2, // Int24
                    4 => 4, // Float32
                    _ => 0
                };
                if (fmtCode == 0) continue;

                proto = "VBAN";
                var payload = packet.AsSpan(28);
                frames = DecodePcmPayload(payload, ch, fmtCode, spf, out fmt);
            }
            else
            {
                continue;
            }

            if (frames <= 0) continue;

            // Send NOMIC_ACK heartbeat every 2.5 seconds back to the phone so auto-shutdown knows PC is live
            long nowTick = Environment.TickCount64;
            if (nowTick - lastAckTick >= 2500)
            {
                lastAckTick = nowTick;
                try { _udp?.Send(AckBytes, AckBytes.Length, remoteEp); } catch { }
            }

            Interlocked.Exchange(ref _lastPacketTicks, nowTick);
            Interlocked.Increment(ref _packetsReceived);
            _lastPhoneEndpoint = remoteEp.Address.ToString();
            _activeProtocol = proto;
            _activeFormat = fmt;

            if (sr != _activeSampleRate || ch != _activeChannels)
            {
                _activeSampleRate = sr;
                _activeChannels = ch;
                _dsp.Configure(sr, ch);
                lock (_audioLock)
                {
                    RebuildOutputsLocked(sr);
                }
            }

            EnsureBuffers(frames);
            _dsp.ProcessInterleaved(_decodeBuf.AsSpan(0, frames * ch), ch, frames, _stereoFloatBuf.AsSpan(0, frames * 2));

            int byteCount = frames * 2 * sizeof(float);
            Buffer.BlockCopy(_stereoFloatBuf, 0, _stereoByteBuf, 0, byteCount);

            lock (_audioLock)
            {
                if (_primaryBuffer != null)
                {
                    // Trim buffer if jitter builds above ~65ms to keep latency ultra-tight
                    int maxQueued = (_activeSampleRate * 2 * 4 * 65) / 1000;
                    if (_primaryBuffer.BufferedBytes > maxQueued)
                    {
                        _primaryBuffer.ClearBuffer();
                    }
                    _primaryBuffer.AddSamples(_stereoByteBuf, 0, byteCount);
                }
                if (_monitorBuffer != null)
                {
                    int maxQueued = (_activeSampleRate * 2 * 4 * 65) / 1000;
                    if (_monitorBuffer.BufferedBytes > maxQueued)
                    {
                        _monitorBuffer.ClearBuffer();
                    }
                    _monitorBuffer.AddSamples(_stereoByteBuf, 0, byteCount);
                }
            }
        }
    }

    private int DecodePcmPayload(ReadOnlySpan<byte> payload, int ch, byte fmtCode, int expectedFrames, out string fmtLabel)
    {
        int bytesPerSample = fmtCode switch
        {
            1 => 2,
            2 => 3,
            4 => 4,
            _ => 0
        };
        fmtLabel = fmtCode switch
        {
            1 => "16-BIT",
            2 => "24-BIT",
            4 => "32F",
            _ => ""
        };
        if (bytesPerSample == 0) return 0;

        int maxFrames = payload.Length / (bytesPerSample * ch);
        int frames = Math.Min(expectedFrames, maxFrames);
        if (frames <= 0) return 0;

        int totalSamples = frames * ch;
        if (_decodeBuf.Length < totalSamples)
        {
            _decodeBuf = new float[totalSamples * 2];
        }

        if (fmtCode == 4) // Float32 LE
        {
            for (int i = 0; i < totalSamples; i++)
            {
                _decodeBuf[i] = BinaryPrimitives.ReadSingleLittleEndian(payload.Slice(i * 4, 4));
            }
        }
        else if (fmtCode == 1) // Int16 LE
        {
            const float inv16 = 1f / 32768f;
            for (int i = 0; i < totalSamples; i++)
            {
                short s = BinaryPrimitives.ReadInt16LittleEndian(payload.Slice(i * 2, 2));
                _decodeBuf[i] = s * inv16;
            }
        }
        else if (fmtCode == 2) // Int24 LE packed
        {
            const float inv24 = 1f / 8388608f;
            for (int i = 0; i < totalSamples; i++)
            {
                int o = i * 3;
                int v = payload[o] | (payload[o + 1] << 8) | ((sbyte)payload[o + 2] << 16);
                _decodeBuf[i] = v * inv24;
            }
        }

        return frames;
    }

    private void EnsureBuffers(int frames)
    {
        int stereoSamples = frames * 2;
        if (_stereoFloatBuf.Length < stereoSamples)
        {
            _stereoFloatBuf = new float[stereoSamples * 2];
        }
        int stereoBytes = stereoSamples * sizeof(float);
        if (_stereoByteBuf.Length < stereoBytes)
        {
            _stereoByteBuf = new byte[stereoBytes * 2];
        }
    }

    private void RebuildOutputsLocked(int sampleRate)
    {
        DisposeOutputsLocked();
        var waveFormat = WaveFormat.CreateIeeeFloatWaveFormat(sampleRate, 2);

        if (!string.IsNullOrWhiteSpace(_primaryDeviceId))
        {
            (_primaryOut, _primaryBuffer) = TryCreateWasapiOutput(_primaryDeviceId, waveFormat);
        }
        if (!string.IsNullOrWhiteSpace(_monitorDeviceId) && _monitorDeviceId != _primaryDeviceId)
        {
            (_monitorOut, _monitorBuffer) = TryCreateWasapiOutput(_monitorDeviceId, waveFormat);
        }
    }

    private (WasapiOut?, BufferedWaveProvider?) TryCreateWasapiOutput(string deviceId, WaveFormat format)
    {
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            var device = enumerator.GetDevice(deviceId);
            var provider = new BufferedWaveProvider(format)
            {
                BufferDuration = TimeSpan.FromMilliseconds(180),
                DiscardOnBufferOverflow = true,
                ReadFully = true
            };
            var wasapi = new WasapiOut(device, AudioClientShareMode.Shared, useEventSync: true, latency: 15);
            wasapi.Init(provider);
            wasapi.Play();
            return (wasapi, provider);
        }
        catch (Exception ex)
        {
            _lastError = $"Audio output error: {ex.Message}";
            return (null, null);
        }
    }

    private void DisposeOutputsLocked()
    {
        try { _primaryOut?.Stop(); } catch { }
        try { _primaryOut?.Dispose(); } catch { }
        _primaryOut = null;
        _primaryBuffer = null;

        try { _monitorOut?.Stop(); } catch { }
        try { _monitorOut?.Dispose(); } catch { }
        _monitorOut = null;
        _monitorBuffer = null;
    }

    public void Dispose()
    {
        Stop();
    }
}
