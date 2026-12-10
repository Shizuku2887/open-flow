use argon2::{
    Argon2, PasswordHash, PasswordHasher, PasswordVerifier,
    password_hash::Error,
};
use tracing::debug;

/// 生成 argon2id 哈希（argon2 0.6 的 hash_password 会自动加随机盐）
pub fn hash_password(password: &str) -> Result<String, String> {
    Argon2::default()
        .hash_password(password.as_bytes())
        .map(|hash| hash.to_string())
        .map_err(|e| e.to_string())
}

pub fn verify_password(
    password: &[u8],
    hash: &str,
) -> Result<bool, Error> {

    let parsed_hash = PasswordHash::new(hash).expect("PasswordHash parse failed");

    let result = Argon2::default()
        .verify_password(password, &parsed_hash);

    debug!("verify_password result: {:?}", result);

    match result {
        Ok(()) => Ok(true),        
        Err(Error::PasswordInvalid) => Ok(false),
        Err(err) => Err(err)
    }
}