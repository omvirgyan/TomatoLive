-- V1__init_schema.sql
-- Initial schema for Tomato Live: users, restaurants, and riders (MySQL 8)

CREATE TABLE users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    full_name VARCHAR(120) NOT NULL,
    email VARCHAR(255) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    phone VARCHAR(20) NULL,
    role VARCHAR(30) NOT NULL DEFAULT 'CUSTOMER',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT chk_users_role CHECK (role IN ('CUSTOMER', 'RESTAURANT_OWNER', 'RIDER', 'ADMIN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE restaurants (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_user_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    description TEXT NULL,
    address VARCHAR(255) NOT NULL,
    city VARCHAR(100) NOT NULL,
    latitude DECIMAL(9, 6) NULL,
    longitude DECIMAL(9, 6) NULL,
    is_open BOOLEAN NOT NULL DEFAULT TRUE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    CONSTRAINT pk_restaurants PRIMARY KEY (id),
    CONSTRAINT fk_restaurants_owner_user FOREIGN KEY (owner_user_id)
        REFERENCES users (id) ON DELETE RESTRICT,
    INDEX idx_restaurants_owner_user_id (owner_user_id),
    INDEX idx_restaurants_city_open (city, is_open)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE riders (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    vehicle_type VARCHAR(30) NOT NULL DEFAULT 'BIKE',
    vehicle_number VARCHAR(30) NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'OFFLINE',
    active_order_count INT NOT NULL DEFAULT 0,
    max_active_orders INT NOT NULL DEFAULT 3,
    current_latitude DECIMAL(9, 6) NULL,
    current_longitude DECIMAL(9, 6) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    CONSTRAINT pk_riders PRIMARY KEY (id),
    CONSTRAINT uq_riders_user_id UNIQUE (user_id),
    CONSTRAINT fk_riders_user FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT chk_riders_vehicle_type CHECK (vehicle_type IN ('BIKE', 'SCOOTER', 'BICYCLE', 'CAR')),
    CONSTRAINT chk_riders_status CHECK (status IN ('OFFLINE', 'AVAILABLE', 'BUSY', 'SUSPENDED')),
    CONSTRAINT chk_riders_max_active_orders CHECK (max_active_orders > 0),
    CONSTRAINT chk_riders_active_order_count_non_negative CHECK (active_order_count >= 0),
    CONSTRAINT chk_riders_capacity_limit CHECK (active_order_count <= max_active_orders),
    INDEX idx_riders_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
