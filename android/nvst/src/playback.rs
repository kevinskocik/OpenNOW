//! Owned by one NVST audio worker. The decoded slice is borrowed until the
//! synchronous AudioTrack write returns. Partial writes are copied by Android.
pub(crate) struct Playback {
    decoder: opus::Decoder,
    samples: Vec<i16>,
}

impl Playback {
    pub(crate) fn new() -> Result<Self, opus::Error> {
        Ok(Self {
            decoder: opus::Decoder::new(48_000, opus::Channels::Stereo)?,
            // Opus permits at most 120 ms per packet.
            samples: vec![0; 5_760 * 2],
        })
    }

    pub(crate) fn decode(&mut self, packet: &[u8]) -> Option<&[u8]> {
        if packet.is_empty() {
            return None;
        }
        let frames = self.decoder.decode(packet, &mut self.samples, false).ok()?;
        let pcm = &self.samples[..frames * 2];
        // Android PCM_16BIT uses native order. The bytes cannot outlive pcm.
        Some(unsafe {
            std::slice::from_raw_parts(pcm.as_ptr().cast(), std::mem::size_of_val(pcm))
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn stereo_packet_lengths_and_restart() {
        for _ in 0..2 {
            let mut playback = Playback::new().unwrap();
            assert!(playback.decode(&[]).is_none());
            assert_eq!(playback.decode(&[0xf8, 0xff, 0xfe]).unwrap().len(), 960 * 4);
            let mut encoder = opus::Encoder::new(48_000, opus::Channels::Stereo, opus::Application::Audio).unwrap();
            let mut packet = [0; 4096];
            for frames in [240, 480, 960] {
                let input: Vec<i16> = (0..frames * 2).map(|i| ((i * 61) % 8000) as i16).collect();
                let n = encoder.encode(&input, &mut packet).unwrap();
                let bytes = playback.decode(&packet[..n]).unwrap();
                assert_eq!(bytes.len(), frames * 4);
                if frames == 960 { assert!(bytes.iter().any(|&v| v != 0)); }
            }
        }
    }
}
