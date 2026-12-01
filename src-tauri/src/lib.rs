mod api;
mod commands;
mod database;
mod models;
mod services;
mod window;

use crate::api::api_client::ApiState;
use crate::services::api::auth_service::{AuthService, RefreshError};
use crate::services::api::sync_service::SyncService;
use crate::services::discord_service;
use crate::services::discord_service::{DiscordState, PresenceState};
use crate::{
    models::timer::SharedTimerState, services::analytics_service::ActiveProjectFilterState,
};
use models::dbstate::DbState;
use models::timer::TimerState;
use sqlx::sqlite::{SqliteConnectOptions, SqlitePoolOptions};
use std::{str::FromStr, sync::Arc, time::Duration};
use tauri::{Emitter, Manager};
use tauri_plugin_log::{RotationStrategy, Target, TargetKind};
use tokio::sync::Mutex;

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    std::panic::set_hook(Box::new(|panic_info| {
        log::error!("Application panicked: {}", panic_info);
    }));

    let base_url = if cfg!(debug_assertions) {
        dotenvy_macro::dotenv!("API_BASE_URL").to_string()
    } else {
        "https://api.solato.app/api/v1".to_string()
    };
    log::info!("Use API URL: {}", base_url);

    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(
            tauri_plugin_log::Builder::new()
                .targets([
                    Target::new(TargetKind::Stdout),
                    Target::new(TargetKind::LogDir { file_name: None }),
                ])
                .level(if cfg!(debug_assertions) {
                    log::LevelFilter::Debug
                } else {
                    log::LevelFilter::Info
                })
                .max_file_size(5_000_000)
                .rotation_strategy(RotationStrategy::KeepAll)
                .build(),
        )
        .setup(move |app| {
            let handle = app.handle().clone();

            // Window
            window::window_menu::build_window_menu(app)?;

            let db_url = if cfg!(debug_assertions) {
                let dev_db_path: std::path::PathBuf =
                    std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("dev.db");
                format!(
                    "sqlite:{}",
                    dev_db_path.to_str().expect("Path contains invalid UTF-8")
                )
            } else {
                let app_dir = handle
                    .path()
                    .app_data_dir()
                    .expect("Failed to get app directory");
                std::fs::create_dir_all(&app_dir).ok();

                let db_path = app_dir.join("database.sqlite");
                format!(
                    "sqlite:{}",
                    db_path.to_str().expect("Path contains invalid UTF-8")
                )
            };

            let connection_options = SqliteConnectOptions::from_str(&db_url)
                .expect("Invalid DB URL")
                .create_if_missing(true)
                .pragma("foreign_keys", "ON")
                .journal_mode(sqlx::sqlite::SqliteJournalMode::Wal);

            let pool = tauri::async_runtime::block_on(async move {
                let pool = SqlitePoolOptions::new()
                    .connect_with(connection_options)
                    .await
                    .expect("Unable to open database file");

                sqlx::migrate!("./migrations")
                    .run(&pool)
                    .await
                    .expect("Unable to run database migrations");

                let db_state = DbState { pool: pool.clone() };

                let _ = services::session_service::delete_incomplete_sessions(&db_state).await;

                handle.manage(db_state.clone());
                let internal_state =
                    Arc::new(std::sync::Mutex::new(TimerState::new(handle.clone()).await));

                let timer_state = SharedTimerState::from(internal_state);
                handle.manage(timer_state);

                let initial_selected_project_ids =
                    sqlx::query!(r#"SELECT id as "id!" FROM projects WHERE is_deleted = 0"#)
                        .fetch_all(&pool)
                        .await
                        .map(|records| records.into_iter().map(|r| r.id).collect::<Vec<String>>())
                        .unwrap_or_else(|e| {
                            log::error!("Failed to fetch initial project IDs: {}", e);
                            Vec::new()
                        });
                handle.manage(ActiveProjectFilterState {
                    selected_project_ids: std::sync::Mutex::new(initial_selected_project_ids),
                });

                let auth_event_handle = handle.clone();
                handle.manage(ApiState::new(base_url).with_auth_change_listener(move || {
                    let _ = auth_event_handle.emit("auth-status-changed", ());
                }));

                handle.manage(DiscordState {
                    client: Mutex::new(None),
                });

                handle.manage(services::power_service::PowerState::new());

                pool
            });

            let app_handle_for_discord = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                if let Err(e) = discord_service::set_discord_presence(
                    app_handle_for_discord,
                    PresenceState::Idle,
                )
                .await
                {
                    log::error!("Failed to set initial Discord presence: {}", e);
                }
            });

            let app_handle_for_startup = app.handle().clone();
            let pool_for_sync = pool.clone();

            tauri::async_runtime::spawn(async move {
                let api_state = app_handle_for_startup.state::<ApiState>();

                match AuthService::restore_session(&api_state).await {
                    Ok(_) => log::info!("Auto-login refresh succeeded."),
                    Err(RefreshError::NoRefreshToken) => {
                        log::info!("No stored refresh token found.");
                    }
                    Err(RefreshError::SessionExpired(msg)) => {
                        log::warn!("Auto-login failed: stored session expired ({}).", msg);
                    }
                    Err(RefreshError::Transient(msg)) => {
                        log::warn!(
                            "Auto-login temporarily failed (will retry when online): {}",
                            msg
                        );
                    }
                }

                let _ = app_handle_for_startup.emit("auth-status-changed", ());

                log::info!("Background sync loop started.");
                loop {
                    if let Some(api_state_guard) = app_handle_for_startup.try_state::<ApiState>() {
                        log::debug!("Triggering scheduled background sync...");
                        if let Err(e) =
                            SyncService::execute_sync(&api_state_guard, &pool_for_sync).await
                        {
                            log::error!("Background sync failed: {}", e);
                        }
                    } else {
                        log::warn!("ApiState not available for background sync yet.");
                    }

                    tokio::time::sleep(Duration::from_secs(1 * 60)).await; // Automatic resync very min
                }
            });

            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { .. } = event {
                let app_handle = window.app_handle();
                services::power_service::set_keep_awake(app_handle, false);

                if let (Some(state), Some(db), Some(api)) = (
                    app_handle.try_state::<SharedTimerState>(),
                    app_handle.try_state::<DbState>(),
                    app_handle.try_state::<ApiState>(),
                ) {
                    let state_handle = state.inner().clone();
                    let db_handle = db.inner().clone();
                    let api_handle = api.inner();

                    tauri::async_runtime::block_on(async {
                        let session_id = {
                            let mut state_lock = state_handle.lock().unwrap();
                            services::timer_service::stop_timer_inner(&mut state_lock)
                        };

                        if let Some(id) = session_id {
                            let _ = services::session_service::stop_session(id, &db_handle).await;
                        }

                        log::info!("Executing final sync before exit...");
                        if let Err(e) = SyncService::execute_sync(api_handle, &db_handle.pool).await
                        {
                            log::error!("Background sync failed: {}", e);
                        }
                    });
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            commands::timer_commands::start_timer,
            commands::timer_commands::stop_timer,
            commands::timer_commands::reset_timer,
            commands::timer_commands::switch_timer_mode,
            commands::timer_commands::get_pomodoro_millis,
            commands::timer_commands::get_stopwatch_millis,
            commands::timer_commands::is_timer_running,
            commands::timer_commands::get_timer_mode,
            commands::timer_commands::get_pomodoro_phase,
            commands::timer_commands::set_selected_project,
            commands::timer_commands::get_selected_project,
            commands::timer_commands::get_pending_sleep_recovery,
            commands::timer_commands::resolve_sleep_recovery,
            commands::project_commands::create_project,
            commands::project_commands::update_project,
            commands::project_commands::update_project_folder,
            commands::project_commands::get_projects,
            commands::project_commands::get_timer_projects,
            commands::project_commands::delete_project,
            commands::folder_commands::create_folder,
            commands::folder_commands::update_folder,
            commands::folder_commands::get_folders,
            commands::folder_commands::delete_folder,
            commands::session_commands::get_sessions,
            commands::session_commands::update_session,
            commands::session_commands::delete_session,
            commands::analytics_commands::get_overall_project_time,
            commands::analytics_commands::get_todays_overall_time,
            commands::analytics_commands::get_most_active_project_name,
            commands::analytics_commands::update_selected_projects,
            commands::analytics_commands::get_analytics_calendar,
            commands::analytics_commands::get_analytics_streak,
            commands::analytics_commands::get_analytics_project_time_share,
            commands::analytics_commands::get_analytics_weekday_time,
            commands::analytics_commands::get_analytics_hourly_time,
            commands::analytics_commands::get_selected_projects,
            commands::settings_commands::get_settings,
            commands::settings_commands::update_settings,
            commands::discord_commands::set_discord_presence,
            commands::api::auth_commands::is_logged_in,
            commands::api::auth_commands::register_user,
            commands::api::auth_commands::login_user,
            commands::api::auth_commands::logout,
            commands::api::auth_commands::verify_user,
            commands::api::auth_commands::forgot_password,
            commands::api::auth_commands::reset_password,
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
