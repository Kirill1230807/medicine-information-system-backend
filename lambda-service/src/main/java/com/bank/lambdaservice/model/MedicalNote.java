package com.bank.lambdaservice.model;

public class MedicalNote {
    private String id;
    private String patientId;
    private String doctorName;
    private String diagnosis;
    private String note;
    private String createdAt;

    public MedicalNote() {
    }

    public MedicalNote(String id, String patientId, String doctorName, String diagnosis, String note, String createdAt) {
        this.id = id;
        this.patientId = patientId;
        this.doctorName = doctorName;
        this.diagnosis = diagnosis;
        this.note = note;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }

    public String getDoctorName() { return doctorName; }
    public void setDoctorName(String doctorName) { this.doctorName = doctorName; }

    public String getDiagnosis() { return diagnosis; }
    public void setDiagnosis(String diagnosis) { this.diagnosis = diagnosis; }

    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }

    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }
}