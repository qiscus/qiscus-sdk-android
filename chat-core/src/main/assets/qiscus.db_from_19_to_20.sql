/**
 * migration db v19 to v20
 */

ALTER TABLE comments ADD COLUMN user_extras TEXT;
