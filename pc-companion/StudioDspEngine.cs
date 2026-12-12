using System;

namespace NoMicNoWorriesPC;

public enum NoiseCancelMode
{
    Off = 0,
    Natural = 1,
    Studio = 2,
    Ultra = 3
}

/// <summary>
/// Real-time 512-point STFT Multi-Mic Studio DSP Engine for Windows PC.
/// Combines:
///  1. Per-channel 80 Hz 2nd-order Butterworth HPF
///  2. 32-bit float preamp (+0..+36 dB) + voice-gated Auto-Level (-15 dBFS)
///  3. Multi-Mic Power Level Difference (PLD) + Magnitude-Squared Cross-Spectral Coherence (MSC)
///     fusing Ch1 (Top) + Ch2 (Rear Camera) ambient references when 2-3+ channels arrive
///  4. SPP-Gated Frequency-Domain Generalized Sidelobe Canceller (FD-GSC) updating complex weights
///     strictly during noise-only frames (SPP &lt; 0.25) so speech is never self-cancelled
///  5. MCRA-style Noise PSD tracker + Ephraim-Malah MMSE-LSA optimal spectral gain + 3-bin smoothing
///  6. Studio Warmth &amp; Presence EQ (170 Hz +1.8 dB, 3.6 kHz +2.4 dB)
///  7. Smooth soft-knee broadcast limiter (-2.0 dBFS knee, -0.25 dBFS ceiling)
/// </summary>
public sealed class StudioDspEngine
{
    private const int FftSize = 512;
    private const int HopSize = 256;
    private const int NumBins = FftSize / 2 + 1; // 257
    private const int MaxChannels = 4;

    private readonly object _sync = new();

    private int _sampleRate = 48000;
    private int _channels = 2;

    // Live user parameters
    public volatile NoiseCancelMode Mode = NoiseCancelMode.Studio;
    public volatile float PreampGainDb = 0f;
    public volatile bool AutoLevelEnabled = true;
    public volatile bool StudioEqEnabled = true;
    public volatile int PrimaryChannelIndex = 0; // 0 = CH1, 1 = CH2, 2 = CH3

    // Live telemetry (read by UI at 60 FPS)
    private readonly float[] _channelPeaks = new float[MaxChannels];
    public volatile float OutputPeak;
    public volatile float NoiseReductionDb;
    public volatile float EffectiveGainDb;
    public volatile bool ClipDetected;

    // HPF state (80 Hz Butterworth)
    private double _hpfB0, _hpfB1, _hpfB2, _hpfA1, _hpfA2;
    private readonly double[] _hpfX1 = new double[MaxChannels];
    private readonly double[] _hpfX2 = new double[MaxChannels];
    private readonly double[] _hpfY1 = new double[MaxChannels];
    private readonly double[] _hpfY2 = new double[MaxChannels];

    // STFT buffers
    private readonly float[] _window = new float[FftSize];
    private readonly float[][] _inRing = new float[MaxChannels][];
    private readonly float[] _outOverlap = new float[FftSize];
    private readonly float[] _readyOut = new float[HopSize];
    private int _hopFill;
    private int _readyRead = HopSize;

    // FFT scratch
    private readonly float[] _priRe = new float[FftSize];
    private readonly float[] _priIm = new float[FftSize];
    private readonly float[] _ref1Re = new float[FftSize];
    private readonly float[] _ref1Im = new float[FftSize];
    private readonly float[] _ref2Re = new float[FftSize];
    private readonly float[] _ref2Im = new float[FftSize];
    private readonly float[] _fftCos = new float[FftSize / 2];
    private readonly float[] _fftSin = new float[FftSize / 2];
    private readonly int[] _bitRev = new int[FftSize];

    // FD-GSC complex weights for Ref1 (Ch1) and Ref2 (Ch2)
    private readonly float[] _w1Re = new float[NumBins];
    private readonly float[] _w1Im = new float[NumBins];
    private readonly float[] _w2Re = new float[NumBins];
    private readonly float[] _w2Im = new float[NumBins];

    // Spectral PSD trackers
    private readonly float[] _priPsd = new float[NumBins];
    private readonly float[] _refPsd = new float[NumBins];
    private readonly float[] _crossRe = new float[NumBins];
    private readonly float[] _crossIm = new float[NumBins];
    private readonly float[] _noisePsd = new float[NumBins];
    private readonly float[] _minPsd = new float[NumBins];
    private readonly float[] _prevCleanPsd = new float[NumBins];
    private readonly float[] _gain = new float[NumBins];
    private readonly float[] _gainSmooth = new float[NumBins];
    private readonly float[] _eqCurve = new float[NumBins];

    // Auto-level & limiter state
    private float _autoLevelGain = 1f;
    private float _noiseFloorRms = 1e-4f;
    private float _limiterEnv = 1f;
    private float _nrDbSmooth;
    private int _frameCounter;

    public StudioDspEngine()
    {
        for (int ch = 0; ch < MaxChannels; ch++)
        {
            _inRing[ch] = new float[FftSize];
        }

        // Sqrt-Hann window for perfect COLA at 50% overlap
        for (int i = 0; i < FftSize; i++)
        {
            double hann = 0.5 * (1.0 - Math.Cos(2.0 * Math.PI * i / FftSize));
            _window[i] = (float)Math.Sqrt(hann);
        }

        // Precompute FFT twiddles and bit-reversal table
        int bits = 9; // log2(512)
        for (int i = 0; i < FftSize; i++)
        {
            int rev = 0;
            int v = i;
            for (int b = 0; b < bits; b++)
            {
                rev = (rev << 1) | (v & 1);
                v >>= 1;
            }
            _bitRev[i] = rev;
        }
        for (int i = 0; i < FftSize / 2; i++)
        {
            double angle = -2.0 * Math.PI * i / FftSize;
            _fftCos[i] = (float)Math.Cos(angle);
            _fftSin[i] = (float)Math.Sin(angle);
        }

        Configure(48000, 2);
    }

    public float GetChannelPeak(int index)
    {
        if (index < 0 || index >= MaxChannels) return 0f;
        return Volatile.Read(ref _channelPeaks[index]);
    }

    public void Configure(int sampleRate, int channels)
    {
        lock (_sync)
        {
            _sampleRate = Math.Clamp(sampleRate, 16000, 96000);
            _channels = Math.Clamp(channels, 1, MaxChannels);
            ComputeHpfCoefficients(80.0, _sampleRate);
            ComputeStudioEqCurve(_sampleRate);
            ResetStateLocked();
        }
    }

    public void Reset()
    {
        lock (_sync)
        {
            ResetStateLocked();
        }
    }

    private void ResetStateLocked()
    {
        Array.Clear(_hpfX1);
        Array.Clear(_hpfX2);
        Array.Clear(_hpfY1);
        Array.Clear(_hpfY2);
        for (int ch = 0; ch < MaxChannels; ch++) Array.Clear(_inRing[ch]);
        Array.Clear(_outOverlap);
        Array.Clear(_readyOut);
        _hopFill = 0;
        _readyRead = HopSize;

        Array.Clear(_w1Re);
        Array.Clear(_w1Im);
        Array.Clear(_w2Re);
        Array.Clear(_w2Im);
        Array.Clear(_crossRe);
        Array.Clear(_crossIm);
        Array.Clear(_prevCleanPsd);

        for (int k = 0; k < NumBins; k++)
        {
            _priPsd[k] = 1e-6f;
            _refPsd[k] = 1e-6f;
            _noisePsd[k] = 1e-6f;
            _minPsd[k] = 1e-6f;
            _gain[k] = 1f;
            _gainSmooth[k] = 1f;
        }

        _autoLevelGain = 1f;
        _noiseFloorRms = 1e-4f;
        _limiterEnv = 1f;
        _nrDbSmooth = 0f;
        _frameCounter = 0;
        NoiseReductionDb = 0f;
        EffectiveGainDb = PreampGainDb;
        OutputPeak = 0f;
        ClipDetected = false;
        for (int ch = 0; ch < MaxChannels; ch++) Volatile.Write(ref _channelPeaks[ch], 0f);
    }

    /// <summary>
    /// Processes interleaved float32 input frames (1..4 channels) and writes processed stereo float32 samples
    /// into <paramref name="stereoOut"/> (length must be at least frameCount * 2).
    /// </summary>
    public void ProcessInterleaved(ReadOnlySpan<float> interleavedIn, int channels, int frameCount, Span<float> stereoOut)
    {
        lock (_sync)
        {
            int chCount = Math.Clamp(channels, 1, MaxChannels);
            if (chCount != _channels)
            {
                _channels = chCount;
            }

            float userGainLin = MathF.Pow(10f, Math.Clamp(PreampGainDb, 0f, 36f) / 20f);
            NoiseCancelMode mode = Mode;
            bool autoLvl = AutoLevelEnabled;
            int priIdx = Math.Clamp(PrimaryChannelIndex, 0, chCount - 1);

            // Map secondary reference channels (excluding priIdx)
            int ref1Idx = -1;
            int ref2Idx = -1;
            for (int c = 0; c < chCount; c++)
            {
                if (c == priIdx) continue;
                if (ref1Idx < 0) ref1Idx = c;
                else if (ref2Idx < 0) ref2Idx = c;
            }

            // Track per-channel peaks with smooth decay
            Span<float> localPeaks = stackalloc float[MaxChannels];
            float sumSqPri = 0f;

            // Step 1: HPF + Preamp + Input Peak Metering
            // Process sample-by-sample into STFT or direct bypass
            float outPeakLocal = 0f;
            bool clipped = false;

            // Compute frame RMS for voice-gated auto-level first
            for (int f = 0; f < frameCount; f++)
            {
                int baseIdx = f * chCount;
                for (int c = 0; c < chCount; c++)
                {
                    float s = interleavedIn[baseIdx + c] * userGainLin;
                    float a = MathF.Abs(s);
                    if (a > localPeaks[c]) localPeaks[c] = a;
                    if (c == priIdx) sumSqPri += s * s;
                }
            }

            float frameRms = MathF.Sqrt(sumSqPri / Math.Max(1, frameCount));
            if (autoLvl)
            {
                // Track quietest noise floor slowly
                if (frameRms < _noiseFloorRms)
                    _noiseFloorRms = 0.85f * _noiseFloorRms + 0.15f * frameRms;
                else
                    _noiseFloorRms = 0.996f * _noiseFloorRms + 0.004f * frameRms;

                // Only adapt auto-level when voice is clearly above background floor
                if (frameRms > MathF.Max(_noiseFloorRms * 2.4f, 0.004f))
                {
                    const float targetRms = 0.178f; // -15 dBFS
                    float desired = Math.Clamp(targetRms / MathF.Max(frameRms, 1e-5f), 0.35f, 6.0f);
                    float alpha = desired < _autoLevelGain ? 0.18f : 0.025f;
                    _autoLevelGain += alpha * (desired - _autoLevelGain);
                }
            }
            else
            {
                _autoLevelGain += 0.15f * (1.0f - _autoLevelGain);
            }

            float totalGainLin = userGainLin * _autoLevelGain;
            EffectiveGainDb = 20f * MathF.Log10(MathF.Max(totalGainLin, 1e-4f));

            // Step 2: Per-sample HPF + STFT (or direct preamp/limiter when Off)
            for (int f = 0; f < frameCount; f++)
            {
                int baseIdx = f * chCount;

                float priSample = ApplyHpf(0, interleavedIn[baseIdx + priIdx] * totalGainLin);
                float r1Sample = ref1Idx >= 0 ? ApplyHpf(1, interleavedIn[baseIdx + ref1Idx] * totalGainLin) : 0f;
                float r2Sample = ref2Idx >= 0 ? ApplyHpf(2, interleavedIn[baseIdx + ref2Idx] * totalGainLin) : 0f;

                float outSample;
                if (mode == NoiseCancelMode.Off)
                {
                    outSample = priSample;
                    _nrDbSmooth *= 0.995f;
                }
                else
                {
                    // Shift STFT rings when hop completes
                    int writePos = FftSize - HopSize + _hopFill;
                    _inRing[0][writePos] = priSample;
                    if (ref1Idx >= 0) _inRing[1][writePos] = r1Sample;
                    if (ref2Idx >= 0) _inRing[2][writePos] = r2Sample;

                    outSample = _readyRead < HopSize ? _readyOut[_readyRead++] : 0f;
                    _hopFill++;

                    if (_hopFill >= HopSize)
                    {
                        ProcessStftFrame(mode, ref1Idx >= 0, ref2Idx >= 0);

                        // Shift input rings left by HopSize
                        Array.Copy(_inRing[0], HopSize, _inRing[0], 0, FftSize - HopSize);
                        if (ref1Idx >= 0) Array.Copy(_inRing[1], HopSize, _inRing[1], 0, FftSize - HopSize);
                        if (ref2Idx >= 0) Array.Copy(_inRing[2], HopSize, _inRing[2], 0, FftSize - HopSize);

                        _hopFill = 0;
                        _readyRead = 0;
                    }
                }

                // Soft-knee broadcast limiter (-2.0 dBFS knee, -0.25 dBFS ceiling)
                float absOut = MathF.Abs(outSample);
                const float knee = 0.794f;
                const float ceiling = 0.971f;
                float targetLimGain = absOut > knee ? (knee + (absOut - knee) * 0.18f) / absOut : 1f;
                float limCoeff = targetLimGain < _limiterEnv ? 0.45f : 0.008f;
                _limiterEnv += limCoeff * (targetLimGain - _limiterEnv);
                outSample *= _limiterEnv;

                if (outSample > ceiling) { outSample = ceiling; clipped = true; }
                else if (outSample < -ceiling) { outSample = -ceiling; clipped = true; }

                float postAbs = MathF.Abs(outSample);
                if (postAbs > outPeakLocal) outPeakLocal = postAbs;

                // Dual-mono stereo output for Windows WASAPI / VB-Cable
                stereoOut[f * 2] = outSample;
                stereoOut[f * 2 + 1] = outSample;
            }

            // Smooth telemetry peaks for clean 60 FPS meter ballistics
            for (int c = 0; c < MaxChannels; c++)
            {
                float prev = Volatile.Read(ref _channelPeaks[c]);
                float next = c < chCount
                    ? (localPeaks[c] > prev ? localPeaks[c] : prev * 0.82f + localPeaks[c] * 0.18f)
                    : prev * 0.7f;
                Volatile.Write(ref _channelPeaks[c], Math.Clamp(next, 0f, 1.2f));
            }

            float prevOut = OutputPeak;
            OutputPeak = Math.Clamp(outPeakLocal > prevOut ? outPeakLocal : prevOut * 0.82f + outPeakLocal * 0.18f, 0f, 1f);
            NoiseReductionDb = Math.Clamp(_nrDbSmooth, 0f, 36f);
            ClipDetected = clipped;
        }
    }

    private void ProcessStftFrame(NoiseCancelMode mode, bool hasRef1, bool hasRef2)
    {
        _frameCounter++;

        // Apply sqrt-Hann window
        for (int i = 0; i < FftSize; i++)
        {
            float w = _window[i];
            _priRe[i] = _inRing[0][i] * w;
            _priIm[i] = 0f;
            if (hasRef1)
            {
                _ref1Re[i] = _inRing[1][i] * w;
                _ref1Im[i] = 0f;
            }
            if (hasRef2)
            {
                _ref2Re[i] = _inRing[2][i] * w;
                _ref2Im[i] = 0f;
            }
        }

        Fft(_priRe, _priIm, inverse: false);
        if (hasRef1) Fft(_ref1Re, _ref1Im, inverse: false);
        if (hasRef2) Fft(_ref2Re, _ref2Im, inverse: false);

        // Mode parameters
        float minGain;
        float overSub;
        float pldStrength;
        switch (mode)
        {
            case NoiseCancelMode.Natural:
                minGain = 0.16f;    // -16 dB floor
                overSub = 1.15f;
                pldStrength = 0.55f;
                break;
            case NoiseCancelMode.Ultra:
                minGain = 0.016f;   // -36 dB floor
                overSub = 1.95f;
                pldStrength = 1.0f;
                break;
            default: // Studio
                minGain = 0.050f;   // -26 dB floor
                overSub = 1.50f;
                pldStrength = 0.80f;
                break;
        }

        bool applyEq = StudioEqEnabled && (mode == NoiseCancelMode.Studio || mode == NoiseCancelMode.Ultra);
        float inEnergy = 0f;
        float outEnergy = 0f;

        for (int k = 0; k < NumBins; k++)
        {
            float pRe = _priRe[k];
            float pIm = _priIm[k];
            float pPow = pRe * pRe + pIm * pIm + 1e-12f;

            // Combine Ref1 (Top) + Ref2 (Rear Camera) reference channels if present
            float r1Re = hasRef1 ? _ref1Re[k] : 0f;
            float r1Im = hasRef1 ? _ref1Im[k] : 0f;
            float r2Re = hasRef2 ? _ref2Re[k] : 0f;
            float r2Im = hasRef2 ? _ref2Im[k] : 0f;

            float refCombRe = hasRef2 ? 0.55f * r1Re + 0.45f * r2Re : r1Re;
            float refCombIm = hasRef2 ? 0.55f * r1Im + 0.45f * r2Im : r1Im;
            float refPow = refCombRe * refCombRe + refCombIm * refCombIm + 1e-12f;

            // Smooth PSDs for PLD & Cross-Spectral Coherence
            const float psdAlpha = 0.72f;
            _priPsd[k] = psdAlpha * _priPsd[k] + (1f - psdAlpha) * pPow;
            _refPsd[k] = psdAlpha * _refPsd[k] + (1f - psdAlpha) * refPow;

            float spatialPrior = 0.5f;
            if (hasRef1)
            {
                // Cross-spectrum P * conj(R)
                float cRe = pRe * refCombRe + pIm * refCombIm;
                float cIm = pIm * refCombRe - pRe * refCombIm;
                _crossRe[k] = psdAlpha * _crossRe[k] + (1f - psdAlpha) * cRe;
                _crossIm[k] = psdAlpha * _crossIm[k] + (1f - psdAlpha) * cIm;

                // Power Level Difference: +1 = voice near primary mic, <=0 = ambient/noise
                float pld = (_priPsd[k] - _refPsd[k]) / (_priPsd[k] + _refPsd[k] + 1e-12f);
                // Magnitude-squared coherence: high when diffuse/far-field correlated noise hits all mics
                float crossMag2 = _crossRe[k] * _crossRe[k] + _crossIm[k] * _crossIm[k];
                float coh = Math.Clamp(crossMag2 / (_priPsd[k] * _refPsd[k] + 1e-12f), 0f, 1f);

                // Near-field voice: positive PLD; far-field noise: low/negative PLD + high coherence
                float pldProb = 1f / (1f + MathF.Exp(-5.5f * (pld - 0.08f)));
                float cohPenalty = coh * (1f - pldProb) * pldStrength;
                spatialPrior = Math.Clamp(pldProb * (1f - 0.55f * cohPenalty), 0.03f, 0.98f);
            }

            // FD-GSC subtraction using previous safe noise-only weights
            float eRe = pRe;
            float eIm = pIm;
            if (hasRef1)
            {
                // Complex multiply w1 * r1
                float sub1Re = _w1Re[k] * r1Re - _w1Im[k] * r1Im;
                float sub1Im = _w1Re[k] * r1Im + _w1Im[k] * r1Re;
                eRe -= sub1Re;
                eIm -= sub1Im;
            }
            if (hasRef2)
            {
                float sub2Re = _w2Re[k] * r2Re - _w2Im[k] * r2Im;
                float sub2Im = _w2Re[k] * r2Im + _w2Im[k] * r2Re;
                eRe -= sub2Re;
                eIm -= sub2Im;
            }

            float ePow = eRe * eRe + eIm * eIm + 1e-12f;
            // Safety clamp: if FD-GSC accidentally increased energy (non-stationary transient), fall back to primary
            if (ePow > pPow * 1.15f)
            {
                eRe = pRe;
                eIm = pIm;
                ePow = pPow;
            }

            // MCRA-style Noise PSD estimation
            if (ePow < _minPsd[k])
                _minPsd[k] = 0.78f * _minPsd[k] + 0.22f * ePow;
            else
                _minPsd[k] = MathF.Min(_minPsd[k] * 1.004f, ePow);

            // Periodic anchor refresh to prevent stale minimum tracking
            if ((_frameCounter & 127) == 0)
            {
                _minPsd[k] = 0.85f * _minPsd[k] + 0.15f * ePow;
            }

            float ratioMin = ePow / (_minPsd[k] + 1e-12f);
            float spectralSpp = ratioMin > 3.2f ? 0.92f : (ratioMin > 1.7f ? 0.45f : 0.06f);
            float spp = hasRef1
                ? Math.Clamp(0.55f * spectralSpp + 0.45f * spatialPrior, 0.02f, 0.98f)
                : spectralSpp;

            // Update noise PSD inversely proportional to speech presence probability
            float noiseAlpha = 0.82f + 0.175f * spp;
            _noisePsd[k] = noiseAlpha * _noisePsd[k] + (1f - noiseAlpha) * ePow;
            if (_noisePsd[k] < _minPsd[k] * 0.9f) _noisePsd[k] = _minPsd[k] * 0.9f;

            // Update FD-GSC complex weights ONLY during noise-only frames (SPP < 0.25)
            if (hasRef1 && spp < 0.25f)
            {
                float mu = 0.08f * (1f - spp * 3.5f);
                float norm1 = r1Re * r1Re + r1Im * r1Im + _priPsd[k] * 0.1f + 1e-9f;
                float g1Re = (eRe * r1Re + eIm * r1Im) / norm1;
                float g1Im = (eIm * r1Re - eRe * r1Im) / norm1;
                _w1Re[k] = Math.Clamp(_w1Re[k] * 0.998f + mu * g1Re, -1.2f, 1.2f);
                _w1Im[k] = Math.Clamp(_w1Im[k] * 0.998f + mu * g1Im, -1.2f, 1.2f);

                if (hasRef2)
                {
                    float norm2 = r2Re * r2Re + r2Im * r2Im + _priPsd[k] * 0.1f + 1e-9f;
                    float g2Re = (eRe * r2Re + eIm * r2Im) / norm2;
                    float g2Im = (eIm * r2Re - eRe * r2Im) / norm2;
                    _w2Re[k] = Math.Clamp(_w2Re[k] * 0.998f + mu * 0.7f * g2Re, -1.0f, 1.0f);
                    _w2Im[k] = Math.Clamp(_w2Im[k] * 0.998f + mu * 0.7f * g2Im, -1.0f, 1.0f);
                }
            }

            // Ephraim-Malah MMSE-LSA optimal spectral gain
            float effNoise = _noisePsd[k] * overSub + 1e-12f;
            float gamma = Math.Clamp(ePow / effNoise, 0.01f, 40f);
            float xi = 0.96f * (_prevCleanPsd[k] / effNoise) + 0.04f * MathF.Max(gamma - 1f, 0f);
            xi = Math.Clamp(xi, 1e-3f, 40f);

            // Boost spatial attenuation when PLD clearly indicates far-field background noise
            if (hasRef1 && spatialPrior < 0.35f)
            {
                xi *= 0.35f + 1.5f * spatialPrior;
            }

            float v = (xi / (1f + xi)) * gamma;
            float e1 = FastExpIntE1(v);
            float gLsa = (xi / (1f + xi)) * MathF.Exp(0.5f * e1);
            gLsa = Math.Clamp(gLsa, minGain, 1.0f);

            // Temporal gain smoothing (prevents pumping)
            _gain[k] = 0.35f * _gain[k] + 0.65f * gLsa;

            // Store clean spectrum into _priRe/_priIm temporarily before 3-bin smooth
            _priRe[k] = eRe;
            _priIm[k] = eIm;

            if (k >= 3 && k <= 140) // Speech band ~280 Hz - 13 kHz for NR meter
            {
                inEnergy += pPow;
            }
        }

        // 3-bin frequency smoothing eliminates residual musical noise artifacts
        _gainSmooth[0] = _gain[0];
        _gainSmooth[NumBins - 1] = _gain[NumBins - 1];
        for (int k = 1; k < NumBins - 1; k++)
        {
            _gainSmooth[k] = 0.2f * _gain[k - 1] + 0.6f * _gain[k] + 0.2f * _gain[k + 1];
        }

        for (int k = 0; k < NumBins; k++)
        {
            float g = _gainSmooth[k];
            float eq = applyEq ? _eqCurve[k] : 1f;
            float totalG = g * eq;

            float outRe = _priRe[k] * totalG;
            float outIm = _priIm[k] * totalG;

            _priRe[k] = outRe;
            _priIm[k] = outIm;

            // Update clean PSD estimate (without EQ boost) for next frame's Decision-Directed a priori SNR
            float cleanRe = outRe / eq;
            float cleanIm = outIm / eq;
            _prevCleanPsd[k] = cleanRe * cleanRe + cleanIm * cleanIm;

            if (k >= 3 && k <= 140)
            {
                outEnergy += _prevCleanPsd[k];
            }

            // Mirror Hermitian symmetry for inverse FFT
            if (k > 0 && k < FftSize / 2)
            {
                _priRe[FftSize - k] = outRe;
                _priIm[FftSize - k] = -outIm;
            }
        }

        // Measure actual noise reduction in dB
        float frameNrDb = inEnergy > 1e-10f
            ? Math.Clamp(10f * MathF.Log10((inEnergy + 1e-12f) / (outEnergy + 1e-12f)), 0f, 36f)
            : 0f;
        _nrDbSmooth = 0.84f * _nrDbSmooth + 0.16f * frameNrDb;

        // Inverse FFT + sqrt-Hann Overlap-Add
        Fft(_priRe, _priIm, inverse: true);

        for (int i = 0; i < FftSize; i++)
        {
            _outOverlap[i] += _priRe[i] * _window[i];
        }
        Array.Copy(_outOverlap, 0, _readyOut, 0, HopSize);
        Array.Copy(_outOverlap, HopSize, _outOverlap, 0, FftSize - HopSize);
        Array.Clear(_outOverlap, FftSize - HopSize, HopSize);
    }

    private float ApplyHpf(int ch, float x)
    {
        double xd = x;
        double y = _hpfB0 * xd + _hpfB1 * _hpfX1[ch] + _hpfB2 * _hpfX2[ch]
                   - _hpfA1 * _hpfY1[ch] - _hpfA2 * _hpfY2[ch];
        _hpfX2[ch] = _hpfX1[ch];
        _hpfX1[ch] = xd;
        _hpfY2[ch] = _hpfY1[ch];
        _hpfY1[ch] = y;
        return (float)y;
    }

    private void ComputeHpfCoefficients(double cutoffHz, int sampleRate)
    {
        double w0 = 2.0 * Math.PI * cutoffHz / sampleRate;
        double cosW0 = Math.Cos(w0);
        double sinW0 = Math.Sin(w0);
        double alpha = sinW0 / Math.Sqrt(2.0); // Q = 0.7071 Butterworth
        double a0 = 1.0 + alpha;
        _hpfB0 = ((1.0 + cosW0) / 2.0) / a0;
        _hpfB1 = -(1.0 + cosW0) / a0;
        _hpfB2 = ((1.0 + cosW0) / 2.0) / a0;
        _hpfA1 = (-2.0 * cosW0) / a0;
        _hpfA2 = (1.0 - alpha) / a0;
    }

    private void ComputeStudioEqCurve(int sampleRate)
    {
        float binHz = (float)sampleRate / FftSize;
        for (int k = 0; k < NumBins; k++)
        {
            float f = k * binHz;
            // Subtle broadcast warmth (+1.8 dB @ 170 Hz) + clarity presence (+2.4 dB @ 3.6 kHz)
            float warmth = 1.8f * MathF.Exp(-MathF.Pow((f - 170f) / 95f, 2f));
            float presence = 2.4f * MathF.Exp(-MathF.Pow((f - 3600f) / 1400f, 2f));
            float deHarsh = -0.8f * MathF.Exp(-MathF.Pow((f - 6800f) / 900f, 2f));
            float totalDb = warmth + presence + deHarsh;
            _eqCurve[k] = MathF.Pow(10f, totalDb / 20f);
        }
    }

    private void Fft(float[] re, float[] im, bool inverse)
    {
        for (int i = 0; i < FftSize; i++)
        {
            int j = _bitRev[i];
            if (j > i)
            {
                (re[i], re[j]) = (re[j], re[i]);
                (im[i], im[j]) = (im[j], im[i]);
            }
        }

        for (int len = 2; len <= FftSize; len <<= 1)
        {
            int half = len >> 1;
            int step = FftSize / len;
            for (int i = 0; i < FftSize; i += len)
            {
                for (int j = 0; j < half; j++)
                {
                    int idx = j * step;
                    float wr = _fftCos[idx];
                    float wi = inverse ? -_fftSin[idx] : _fftSin[idx];

                    int u = i + j;
                    int v = u + half;

                    float tr = re[v] * wr - im[v] * wi;
                    float ti = re[v] * wi + im[v] * wr;

                    re[v] = re[u] - tr;
                    im[v] = im[u] - ti;
                    re[u] += tr;
                    im[u] += ti;
                }
            }
        }

        if (inverse)
        {
            const float invN = 1f / FftSize;
            for (int i = 0; i < FftSize; i++)
            {
                re[i] *= invN;
                im[i] *= invN;
            }
        }
    }

    /// <summary>
    /// Fast Abramowitz &amp; Stegun approximation of Exponential Integral E1(x) for MMSE-LSA.
    /// </summary>
    private static float FastExpIntE1(float x)
    {
        if (x < 1e-4f) return 8.6f;
        if (x > 12f) return 0f;
        if (x <= 1f)
        {
            return -MathF.Log(x) - 0.57721566f + x * (0.99999193f - x * (0.24991055f - x * (0.05519968f - x * 0.00976004f)));
        }
        float num = x * (x + 2.334733f) + 0.250621f;
        float den = x * (x + 3.330657f) + 1.681534f;
        return (MathF.Exp(-x) / x) * (num / den);
    }
}
