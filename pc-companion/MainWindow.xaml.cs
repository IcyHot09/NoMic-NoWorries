using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;

namespace NoMicNoWorriesPC;

public partial class MainWindow : Window
{
    private readonly StudioDspEngine _dsp = new();
    private readonly UdpAudioBridge _bridge;
    private readonly DispatcherTimer _meterTimer;

    private static readonly SolidColorBrush BrushMint = new(Color.FromRgb(0x22, 0xE5, 0x8B));
    private static readonly SolidColorBrush BrushAmber = new(Color.FromRgb(0xFF, 0xB0, 0x20));
    private static readonly SolidColorBrush BrushCrimson = new(Color.FromRgb(0xFF, 0x3B, 0x5C));
    private static readonly SolidColorBrush BrushMutedDot = new(Color.FromRgb(0x4B, 0x55, 0x63));
    private static readonly SolidColorBrush BrushStartBg = new(Color.FromRgb(0x12, 0x30, 0x25));
    private static readonly SolidColorBrush BrushStopBg = new(Color.FromRgb(0x36, 0x15, 0x1D));

    private bool _isInitializing = true;

    public MainWindow()
    {
        InitializeComponent();
        _bridge = new UdpAudioBridge(_dsp);

        LocalIpText.Text = DetectBestLanIpv4();
        PopulateAudioDevices();

        _meterTimer = new DispatcherTimer
        {
            Interval = TimeSpan.FromMilliseconds(33) // ~30 FPS crisp studio meters
        };
        _meterTimer.Tick += MeterTimer_Tick;
        _meterTimer.Start();

        _isInitializing = false;
        Closed += (_, _) =>
        {
            _meterTimer.Stop();
            _bridge.Dispose();
        };
    }

    private void PopulateAudioDevices()
    {
        var prevOutId = (OutputDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;
        var prevMonId = (MonitorDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;

        List<AudioDeviceItem> devices = UdpAudioBridge.GetOutputDevices();

        OutputDeviceCombo.ItemsSource = devices;
        var monitorList = new List<AudioDeviceItem>
        {
            new() { Id = "", Name = "Off (No local headphone monitoring)" }
        };
        monitorList.AddRange(devices);
        MonitorDeviceCombo.ItemsSource = monitorList;

        // Auto-select VB-Cable if present, else restore previous or pick first
        var vbCable = devices.FirstOrDefault(d => d.IsVbCable);
        var selectedOut = devices.FirstOrDefault(d => d.Id == prevOutId) ?? vbCable ?? devices.FirstOrDefault();
        OutputDeviceCombo.SelectedItem = selectedOut;

        var selectedMon = monitorList.FirstOrDefault(d => d.Id == prevMonId) ?? monitorList.First();
        MonitorDeviceCombo.SelectedItem = selectedMon;

        VbCableHintText.Visibility = vbCable == null ? Visibility.Visible : Visibility.Collapsed;
    }

    private void StartStopButton_Click(object sender, RoutedEventArgs e)
    {
        var tel = _bridge.GetTelemetry();
        if (tel.IsRunning)
        {
            _bridge.Stop();
            UpdateStartStopVisual(running: false);
            return;
        }

        if (!int.TryParse(PortTextBox.Text.Trim(), out int port) || port < 1024 || port > 65535)
        {
            MessageBox.Show("Please enter a valid UDP port between 1024 and 65535 (default: 6985).",
                "Invalid Port", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }

        var outId = (OutputDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;
        var monId = (MonitorDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;

        try
        {
            _bridge.Start(port, outId, string.IsNullOrWhiteSpace(monId) ? null : monId);
            UpdateStartStopVisual(running: true);
        }
        catch (Exception ex)
        {
            MessageBox.Show($"Could not start audio engine on UDP port {port}:\n\n{ex.Message}",
                "Engine Error", MessageBoxButton.OK, MessageBoxImage.Error);
            UpdateStartStopVisual(running: false);
        }
    }

    private void UpdateStartStopVisual(bool running)
    {
        PortTextBox.IsEnabled = !running;
        if (running)
        {
            StartStopButton.Content = "STOP ENGINE";
            StartStopButton.Background = BrushStopBg;
            StartStopButton.BorderBrush = BrushCrimson;
            StartStopButton.Foreground = BrushCrimson;
        }
        else
        {
            StartStopButton.Content = "START ENGINE";
            StartStopButton.Background = BrushStartBg;
            StartStopButton.BorderBrush = BrushMint;
            StartStopButton.Foreground = BrushMint;
        }
    }

    private void CopyIpButton_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            Clipboard.SetText(LocalIpText.Text);
            CopyIpButton.Content = "COPIED";
            var reset = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1.4) };
            reset.Tick += (_, _) =>
            {
                CopyIpButton.Content = "COPY";
                reset.Stop();
            };
            reset.Start();
        }
        catch
        {
            // Ignore clipboard contention
        }
    }

    private void RefreshDevicesButton_Click(object sender, RoutedEventArgs e)
    {
        _isInitializing = true;
        PopulateAudioDevices();
        _isInitializing = false;
        ApplySelectedDevices();
    }

    private void DeviceCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        ApplySelectedDevices();
    }

    private void ApplySelectedDevices()
    {
        var outId = (OutputDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;
        var monId = (MonitorDeviceCombo.SelectedItem as AudioDeviceItem)?.Id;
        _bridge.UpdateDevices(outId, string.IsNullOrWhiteSpace(monId) ? null : monId);
    }

    private void NcMode_Checked(object sender, RoutedEventArgs e)
    {
        if (ModeOff?.IsChecked == true) _dsp.Mode = NoiseCancelMode.Off;
        else if (ModeNatural?.IsChecked == true) _dsp.Mode = NoiseCancelMode.Natural;
        else if (ModeStudio?.IsChecked == true) _dsp.Mode = NoiseCancelMode.Studio;
        else if (ModeUltra?.IsChecked == true) _dsp.Mode = NoiseCancelMode.Ultra;
    }

    private void PreampSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (PreampValueText == null) return;
        int db = (int)Math.Round(e.NewValue);
        _dsp.PreampGainDb = db;
        PreampValueText.Text = $"+{db} dB";
    }

    private void AutoLevelToggle_Click(object sender, RoutedEventArgs e)
    {
        _dsp.AutoLevelEnabled = AutoLevelToggle.IsChecked == true;
    }

    private void StudioEqToggle_Click(object sender, RoutedEventArgs e)
    {
        _dsp.StudioEqEnabled = StudioEqToggle.IsChecked == true;
    }

    private void VoiceCh_Checked(object sender, RoutedEventArgs e)
    {
        if (VoiceCh1?.IsChecked == true) _dsp.PrimaryChannelIndex = 0;
        else if (VoiceCh2?.IsChecked == true) _dsp.PrimaryChannelIndex = 1;
        else if (VoiceCh3?.IsChecked == true) _dsp.PrimaryChannelIndex = 2;
    }

    private void MeterTimer_Tick(object? sender, EventArgs e)
    {
        var tel = _bridge.GetTelemetry();
        double trackWidth = Math.Max(40, MeterTrackHost.ActualWidth);

        if (tel.IsPhoneConnected)
        {
            LiveDot.Fill = BrushMint;
            StatusSubtitle.Text = $"CONNECTED TO {tel.PhoneEndpoint} · HEARTBEAT ACTIVE";
            StreamSpecsText.Text = $"{tel.Protocol} · {tel.Channels}CH · {tel.SampleRateHz / 1000}kHz · {tel.FormatLabel}";
        }
        else if (tel.IsRunning)
        {
            LiveDot.Fill = BrushAmber;
            StatusSubtitle.Text = $"LISTENING ON UDP :{PortTextBox.Text.Trim()} · Tap Mic on Phone to Go Live";
            StreamSpecsText.Text = "WAITING FOR PHONE";
        }
        else
        {
            LiveDot.Fill = BrushMutedDot;
            StatusSubtitle.Text = tel.LastError ?? "STANDBY · Select VB-Cable and click START";
            StreamSpecsText.Text = "STANDBY";
        }

        float p1 = tel.IsPhoneConnected ? _dsp.GetChannelPeak(0) : 0f;
        float p2 = tel.IsPhoneConnected && tel.Channels >= 2 ? _dsp.GetChannelPeak(1) : 0f;
        float p3 = tel.IsPhoneConnected && tel.Channels >= 3 ? _dsp.GetChannelPeak(2) : 0f;
        float pOut = tel.IsPhoneConnected ? _dsp.OutputPeak : 0f;
        float nrDb = tel.IsPhoneConnected ? _dsp.NoiseReductionDb : 0f;

        UpdateBar(MeterCh1, MeterCh1Text, p1, trackWidth, active: tel.IsPhoneConnected);
        UpdateBar(MeterCh2, MeterCh2Text, p2, trackWidth, active: tel.IsPhoneConnected && tel.Channels >= 2);
        UpdateBar(MeterCh3, MeterCh3Text, p3, trackWidth, active: tel.IsPhoneConnected && tel.Channels >= 3);

        MeterNr.Width = Math.Clamp(nrDb / 30.0, 0.0, 1.0) * trackWidth;
        MeterNrText.Text = nrDb >= 0.3f ? $"-{nrDb:0.0} dB" : "0.0 dB";

        UpdateBar(MeterOut, MeterOutText, pOut, trackWidth, active: tel.IsPhoneConnected);
        MeterOut.Background = _dsp.ClipDetected ? BrushCrimson : (pOut > 0.85f ? BrushAmber : BrushMint);

        float effGain = _dsp.EffectiveGainDb;
        ActiveGainBadge.Text = effGain >= 0 ? $"+{effGain:0.0} dB" : $"{effGain:0.0} dB";
    }

    private static void UpdateBar(Border bar, TextBlock label, float peak, double maxWidth, bool active)
    {
        if (!active)
        {
            bar.Width = 0;
            label.Text = "OFF";
            return;
        }
        double db = peak > 1e-5f ? 20.0 * Math.Log10(peak) : -60.0;
        double norm = Math.Clamp((db + 60.0) / 60.0, 0.0, 1.0);
        bar.Width = norm * maxWidth;
        label.Text = db <= -59.5 ? "-∞ dB" : $"{db:0.0} dB";
    }

    private static string DetectBestLanIpv4()
    {
        try
        {
            // Trick: connect a UDP socket to a public IP (no packets sent) to ask Windows which local interface routes out
            using var s = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            s.Connect("8.8.8.8", 65530);
            if (s.LocalEndPoint is IPEndPoint ep)
            {
                return ep.Address.ToString();
            }
        }
        catch
        {
            // Fallback to NIC scan
        }

        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(ua.Address))
                    {
                        return ua.Address.ToString();
                    }
                }
            }
        }
        catch
        {
            // Ignore
        }

        return "127.0.0.1";
    }
}
