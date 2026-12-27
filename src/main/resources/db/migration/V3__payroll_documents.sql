CREATE TABLE payroll_documents (
    id UUID PRIMARY KEY,
    client_id UUID NOT NULL,
    project_id UUID NOT NULL,
    run_id UUID,
    employee_id UUID,
    type VARCHAR(32) NOT NULL CHECK (type IN ('AGREEMENT','APPLICATION','EMPLOYEE_ENROLLMENT','PAYROLL_REGISTER','TAX_EVIDENCE','BANK_RESPONSE')),
    file_name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(64) NOT NULL CHECK (mime_type IN ('application/pdf','application/xml','text/xml','text/csv','text/plain')),
    size BIGINT NOT NULL CHECK (size BETWEEN 1 AND 10485760),
    sha256 VARCHAR(64) NOT NULL,
    bank_reference VARCHAR(128),
    document_number VARCHAR(128),
    document_date DATE,
    state VARCHAR(32) NOT NULL CHECK (state IN ('STORED','SUBMITTED','ACCEPTED','REJECTED','REVOKED')),
    version BIGINT NOT NULL DEFAULT 0,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_by VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX payroll_documents_client_project ON payroll_documents(client_id, project_id, created_at DESC, id DESC);
CREATE INDEX payroll_documents_run ON payroll_documents(client_id, project_id, run_id) WHERE run_id IS NOT NULL;
CREATE TABLE payroll_document_content (
    id UUID PRIMARY KEY REFERENCES payroll_documents(id),
    content BYTEA NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 10485760)
);
