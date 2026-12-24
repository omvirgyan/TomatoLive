-- V2__align_users_role_model.sql
-- Align users table roles with Tomato Live contract: CUSTOMER, RESTAURANT, RIDER, ADMIN

ALTER TABLE users
    DROP CHECK chk_users_role;

UPDATE users
SET role = 'RESTAURANT'
WHERE role = 'RESTAURANT_OWNER';

ALTER TABLE users
    ADD CONSTRAINT chk_users_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'));

ALTER TABLE users
    MODIFY COLUMN full_name VARCHAR(120) NULL;

CREATE INDEX idx_users_role ON users (role);
