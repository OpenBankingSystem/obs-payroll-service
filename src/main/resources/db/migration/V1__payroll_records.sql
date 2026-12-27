CREATE TABLE payroll_record (
 id uuid PRIMARY KEY, client_id uuid NOT NULL, project_id uuid NOT NULL, employee_id uuid,
 kind varchar(32) NOT NULL CHECK (kind IN ('PROJECT','EMPLOYEE','TIME_ENTRY','MONTH_REPORT','RUN')),
 period varchar(10), external_reference varchar(128), tax_id varchar(10), revision bigint NOT NULL CHECK (revision > 0),
 data text NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
);
CREATE INDEX payroll_record_scope ON payroll_record(client_id,project_id,kind,employee_id,period);
CREATE UNIQUE INDEX payroll_employee_identity ON payroll_record(client_id,tax_id) WHERE kind='EMPLOYEE';
CREATE UNIQUE INDEX payroll_employee_external ON payroll_record(client_id,project_id,external_reference) WHERE kind='EMPLOYEE';
CREATE UNIQUE INDEX payroll_work_period ON payroll_record(client_id,project_id,kind,employee_id,period) WHERE kind IN ('TIME_ENTRY','MONTH_REPORT');
CREATE TABLE payroll_receipt (client_id uuid NOT NULL, actor varchar(255) NOT NULL, key varchar(128) NOT NULL,
 fingerprint varchar(64) NOT NULL, response text NOT NULL, PRIMARY KEY(client_id,actor,key));
CREATE TABLE payroll_audit (id uuid PRIMARY KEY, client_id uuid NOT NULL, project_id uuid NOT NULL,
 subject_id uuid NOT NULL, actor varchar(255) NOT NULL, event varchar(64) NOT NULL, occurred_at timestamptz NOT NULL);
CREATE TABLE payroll_settlement (client_id uuid NOT NULL, employee_id uuid NOT NULL, period varchar(7) NOT NULL,
 run_id uuid NOT NULL REFERENCES payroll_record(id), PRIMARY KEY(client_id,employee_id,period));
CREATE TABLE payroll_payment_job (id uuid PRIMARY KEY, client_id uuid NOT NULL, project_id uuid NOT NULL,
 run_id uuid NOT NULL REFERENCES payroll_record(id), instruction text NOT NULL, payment_id uuid,
 payment_revision bigint, payment_state varchar(32), state varchar(24) NOT NULL DEFAULT 'PENDING',
 attempts integer NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT current_timestamp,
 lease_id uuid, lease_until timestamptz, last_error varchar(64), created_at timestamptz NOT NULL DEFAULT current_timestamp);
CREATE INDEX payroll_payment_due ON payroll_payment_job(next_attempt_at) WHERE state<>'COMPLETE';
