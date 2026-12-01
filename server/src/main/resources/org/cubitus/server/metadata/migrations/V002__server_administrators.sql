CREATE TABLE cubitus_server_administrator (
    issuer text COLLATE "C" NOT NULL CHECK (length(btrim(issuer)) > 0),
    subject text COLLATE "C" NOT NULL CHECK (length(btrim(subject)) > 0),
    bootstrap boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (issuer, subject)
);

CREATE UNIQUE INDEX cubitus_one_bootstrap_administrator
    ON cubitus_server_administrator (bootstrap) WHERE bootstrap = true;
