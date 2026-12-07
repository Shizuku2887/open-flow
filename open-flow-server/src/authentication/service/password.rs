use argon2::{Argon2, PasswordHash, PasswordVerifier, password_hash::Error};
use tracing::debug;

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