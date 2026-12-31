// YsfDecode.cs - decode YSF (System Fusion) voice with vocals.dll from C#
// (.NET 6 or newer, Windows or Linux; docs/INTEGRATION.md). Decodes a
// ysf_cap capture to a WAV file; YsfDecoder is the part to reuse.
//
//   dotnet run -- CAPTURE.ysc OUT.wav
//
// vocals.dll (libvocals.so on Linux) must be built with HR=1 and copied next
// to the program (YsfDecode.csproj copies it from this folder).
using System;
using System.IO;
using System.Runtime.InteropServices;

/// <summary>Turns 120-byte YSF radio frames into 8000 Hz, 16-bit mono audio.
/// Use one per channel.</summary>
sealed class YsfDecoder : IDisposable
{
    const int VOC_MODE_HR49 = 1;      // include/voc_codec.h
    public const int Samples = 800;   // 100 ms per radio frame

    [DllImport("vocals")] static extern IntPtr voc_dec_new(int mode);
    [DllImport("vocals")] static extern void voc_dec_free(IntPtr d);
    [DllImport("vocals")] static extern int voc_ysf_decode(IntPtr d, byte[] frame, short[] pcm);

    IntPtr dec;
    readonly short[] pcm = new short[Samples];
    readonly float gain;

    public YsfDecoder(float gainDb = 18f)
    {
        dec = voc_dec_new(VOC_MODE_HR49);
        if (dec == IntPtr.Zero)
            throw new InvalidOperationException("vocals has no half-rate mode: rebuild it with HR=1");
        gain = MathF.Pow(10f, gainDb / 20f);   // the decoder's output is quiet; Omnivox adds 18 dB
    }

    /// <summary>frame: the 120 bytes at offset 35 of a 155-byte YSFD packet.
    /// Returns 800 samples, or null when the frame carries no voice.</summary>
    public short[]? Decode(byte[] frame)
    {
        if (voc_ysf_decode(dec, frame, pcm) != Samples) return null;
        var output = new short[Samples];
        for (int i = 0; i < Samples; i++)
            output[i] = (short)Math.Clamp((int)(pcm[i] * gain), short.MinValue, short.MaxValue);
        return output;
    }

    public void Dispose()
    {
        if (dec != IntPtr.Zero) { voc_dec_free(dec); dec = IntPtr.Zero; }
    }
}

static class Program
{
    static int Main(string[] args)
    {
        if (args.Length != 2) { Console.Error.WriteLine("usage: YsfDecode CAPTURE.ysc OUT.wav"); return 2; }
        using var dec = new YsfDecoder();
        using var input = new BinaryReader(File.OpenRead(args[0]));
        var audio = new MemoryStream();
        int frames = 0;
        while (input.BaseStream.Position + 10 <= input.BaseStream.Length)
        {
            input.ReadUInt64();                       // microseconds
            int n = input.ReadUInt16();
            byte[] pkt = input.ReadBytes(n);
            if (n != 155 || pkt[0] != 'Y' || pkt[1] != 'S' || pkt[2] != 'F' || pkt[3] != 'D') continue;
            short[]? pcm = dec.Decode(pkt[35..155]);
            if (pcm == null) continue;
            foreach (short s in pcm) { audio.WriteByte((byte)s); audio.WriteByte((byte)(s >> 8)); }
            frames++;
        }
        WriteWav(args[1], audio.ToArray());
        Console.WriteLine($"{frames} voice frames, {frames * 0.1:F1} s of audio, in {args[1]}");
        return 0;
    }

    static void WriteWav(string path, byte[] pcm)
    {
        using var w = new BinaryWriter(File.Create(path));
        w.Write("RIFF"u8); w.Write(36 + pcm.Length); w.Write("WAVE"u8);
        w.Write("fmt "u8); w.Write(16); w.Write((short)1); w.Write((short)1);
        w.Write(8000); w.Write(16000); w.Write((short)2); w.Write((short)16);
        w.Write("data"u8); w.Write(pcm.Length); w.Write(pcm);
    }
}
