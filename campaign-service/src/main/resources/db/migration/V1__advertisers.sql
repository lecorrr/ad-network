-- Who may create campaigns. The key itself is never stored: whoever reads this table cannot act as an advertiser.
CREATE TABLE advertisers
(
    id         integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       text        NOT NULL,
    key_hash   bytea       NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT advertisers_name_has_1_to_100_characters CHECK (length(name) BETWEEN 1 AND 100),
    CONSTRAINT advertisers_key_hash_is_sha256 CHECK (octet_length(key_hash) = 32),
    CONSTRAINT advertisers_one_per_name UNIQUE (name),
    CONSTRAINT advertisers_one_per_key UNIQUE (key_hash)
);

GRANT SELECT, INSERT ON advertisers TO ${app_role};
