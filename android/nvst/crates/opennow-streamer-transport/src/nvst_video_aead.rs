//! Android ARM32 lacks the RustCrypto AArch64 runtime dispatch path.
//! Use AWS-LC's CPU dispatch and negotiated GCM tag length for video SRTP.
use aws_lc_sys as ffi;
use std::ptr::NonNull;

pub(crate) struct VideoAead {
    ctx: NonNull<ffi::EVP_AEAD_CTX>,
    tag_len: usize,
}

// SAFETY: AWS-LC permits concurrent opens on an initialized immutable AEAD
// context. Drop has exclusive access and is the only owner of the allocation.
unsafe impl Send for VideoAead {}
unsafe impl Sync for VideoAead {}

impl Drop for VideoAead {
    fn drop(&mut self) {
        // SAFETY: this is the unique allocation returned by EVP_AEAD_CTX_new.
        unsafe { ffi::EVP_AEAD_CTX_free(self.ctx.as_ptr()) }
    }
}

impl VideoAead {
    pub(super) fn new(key: &[u8], tag_len: usize) -> Option<Self> {
        if !matches!(tag_len, 8 | 16) {
            return None;
        }
        // SAFETY: static algorithm descriptors and a matching key slice. The
        // constructor copies the key, and null means initialization failed.
        unsafe {
            let alg = match key.len() {
                16 => ffi::EVP_aead_aes_128_gcm(),
                32 => ffi::EVP_aead_aes_256_gcm(),
                _ => return None,
            };
            let ctx = NonNull::new(ffi::EVP_AEAD_CTX_new(alg, key.as_ptr(), key.len(), tag_len))?;
            Some(Self { ctx, tag_len })
        }
    }

    pub(crate) fn open(
        &self,
        iv: &[u8; 12],
        aad: &[u8],
        ciphertext: &[u8],
        tag: &[u8],
    ) -> Option<Vec<u8>> {
        if tag.len() != self.tag_len {
            return None;
        }
        let mut packet = Vec::with_capacity(aad.len() + ciphertext.len());
        packet.extend_from_slice(aad);
        // SAFETY: the spare capacity fits the whole ciphertext. open_gather
        // writes exactly that many bytes on success, independent of the AAD.
        // Never expose any output or retry on authentication failure.
        unsafe {
            let ok = ffi::EVP_AEAD_CTX_open_gather(
                self.ctx.as_ptr(),
                packet.spare_capacity_mut().as_mut_ptr().cast(),
                iv.as_ptr(),
                iv.len(),
                ciphertext.as_ptr(),
                ciphertext.len(),
                tag.as_ptr(),
                tag.len(),
                aad.as_ptr(),
                aad.len(),
            );
            if ok != 1 {
                return None;
            }
            packet.set_len(aad.len() + ciphertext.len());
        }
        Some(packet)
    }
}
