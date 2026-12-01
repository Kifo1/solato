use crate::api::api_client::ApiState;
use crate::services::api::auth_service::{
    AuthService, ForgotPasswordRequest, LoginRequest, RegisterRequest, ResetPasswordRequest,
    VerifyRequest,
};
use serde::Serialize;
use tauri::State;

#[derive(Serialize)]
pub struct CommandResponse {
    pub success: bool,
    pub message: String,
}

#[tauri::command]
pub async fn is_logged_in(api_state: State<'_, ApiState>) -> Result<bool, String> {
    Ok(api_state.is_logged_in())
}

#[tauri::command]
pub async fn register_user(
    payload: RegisterRequest,
    api_state: State<'_, ApiState>,
) -> Result<CommandResponse, String> {
    match AuthService::register(&api_state, payload).await {
        Ok(msg) => Ok(CommandResponse {
            success: true,
            message: msg,
        }),
        Err(err) => Ok(CommandResponse {
            success: false,
            message: err,
        }),
    }
}

#[tauri::command]
pub async fn verify_user(
    payload: VerifyRequest,
    api_state: State<'_, ApiState>,
) -> Result<CommandResponse, String> {
    match AuthService::verify(&api_state, payload).await {
        Ok(msg) => Ok(CommandResponse {
            success: true,
            message: msg,
        }),
        Err(err) => Ok(CommandResponse {
            success: false,
            message: err,
        }),
    }
}

#[tauri::command]
pub async fn login_user(
    payload: LoginRequest,
    api_state: State<'_, ApiState>,
) -> Result<CommandResponse, String> {
    match AuthService::login(&api_state, payload).await {
        Ok(msg) => Ok(CommandResponse {
            success: true,
            message: msg,
        }),
        Err(err) => Ok(CommandResponse {
            success: false,
            message: err,
        }),
    }
}

#[tauri::command]
pub async fn forgot_password(
    payload: ForgotPasswordRequest,
    api_state: State<'_, ApiState>,
) -> Result<CommandResponse, String> {
    match AuthService::forgot_password(&api_state, payload).await {
        Ok(msg) => Ok(CommandResponse {
            success: true,
            message: msg,
        }),
        Err(err) => Ok(CommandResponse {
            success: false,
            message: err,
        }),
    }
}

#[tauri::command]
pub async fn reset_password(
    payload: ResetPasswordRequest,
    api_state: State<'_, ApiState>,
) -> Result<CommandResponse, String> {
    match AuthService::reset_password(&api_state, payload).await {
        Ok(msg) => Ok(CommandResponse {
            success: true,
            message: msg,
        }),
        Err(err) => Ok(CommandResponse {
            success: false,
            message: err,
        }),
    }
}

#[tauri::command]
pub async fn logout(api_state: State<'_, ApiState>) -> Result<String, String> {
    AuthService::logout(&api_state).await
}
