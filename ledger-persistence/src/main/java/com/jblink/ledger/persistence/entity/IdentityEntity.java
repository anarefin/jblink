package com.jblink.ledger.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.identity} (02 §2.3). {@code tenant_id} defaults to the bound tenant, as on
 * every RLS table. A tokenized field holds its token in the same column. {@code toString} is not
 * overridden, so no field value is ever printed.
 */
@Entity
@Table(name = "identity")
public class IdentityEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "identity_id", nullable = false, updatable = false)
  private String identityId;

  @Column(name = "identity_type")
  private @Nullable String identityType;

  @Column(name = "first_name")
  private @Nullable String firstName;

  @Column(name = "last_name")
  private @Nullable String lastName;

  @Column(name = "other_names")
  private @Nullable String otherNames;

  @Column(name = "gender")
  private @Nullable String gender;

  @Column(name = "email_address")
  private @Nullable String emailAddress;

  @Column(name = "phone_number")
  private @Nullable String phoneNumber;

  @Column(name = "nationality")
  private @Nullable String nationality;

  @Column(name = "organization_name")
  private @Nullable String organizationName;

  @Column(name = "category")
  private @Nullable String category;

  @Column(name = "street")
  private @Nullable String street;

  @Column(name = "country")
  private @Nullable String country;

  @Column(name = "state")
  private @Nullable String state;

  @Column(name = "post_code")
  private @Nullable String postCode;

  @Column(name = "city")
  private @Nullable String city;

  @Column(name = "dob")
  private @Nullable LocalDate dob;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "meta_data", nullable = false)
  private Map<String, Object> metaData = new LinkedHashMap<>();

  protected IdentityEntity() {
    this.identityId = "";
  }

  public IdentityEntity(String identityId) {
    this.identityId = identityId;
  }

  public @Nullable Long getId() {
    return id;
  }

  public String getTenantId() {
    if (tenantId == null) {
      throw new IllegalStateException("tenant_id is assigned by the database on insert");
    }
    return tenantId;
  }

  public String getIdentityId() {
    return identityId;
  }

  public @Nullable String getIdentityType() {
    return identityType;
  }

  public void setIdentityType(@Nullable String identityType) {
    this.identityType = identityType;
  }

  public @Nullable String getFirstName() {
    return firstName;
  }

  public void setFirstName(@Nullable String firstName) {
    this.firstName = firstName;
  }

  public @Nullable String getLastName() {
    return lastName;
  }

  public void setLastName(@Nullable String lastName) {
    this.lastName = lastName;
  }

  public @Nullable String getOtherNames() {
    return otherNames;
  }

  public void setOtherNames(@Nullable String otherNames) {
    this.otherNames = otherNames;
  }

  public @Nullable String getGender() {
    return gender;
  }

  public void setGender(@Nullable String gender) {
    this.gender = gender;
  }

  public @Nullable String getEmailAddress() {
    return emailAddress;
  }

  public void setEmailAddress(@Nullable String emailAddress) {
    this.emailAddress = emailAddress;
  }

  public @Nullable String getPhoneNumber() {
    return phoneNumber;
  }

  public void setPhoneNumber(@Nullable String phoneNumber) {
    this.phoneNumber = phoneNumber;
  }

  public @Nullable String getNationality() {
    return nationality;
  }

  public void setNationality(@Nullable String nationality) {
    this.nationality = nationality;
  }

  public @Nullable String getOrganizationName() {
    return organizationName;
  }

  public void setOrganizationName(@Nullable String organizationName) {
    this.organizationName = organizationName;
  }

  public @Nullable String getCategory() {
    return category;
  }

  public void setCategory(@Nullable String category) {
    this.category = category;
  }

  public @Nullable String getStreet() {
    return street;
  }

  public void setStreet(@Nullable String street) {
    this.street = street;
  }

  public @Nullable String getCountry() {
    return country;
  }

  public void setCountry(@Nullable String country) {
    this.country = country;
  }

  public @Nullable String getState() {
    return state;
  }

  public void setState(@Nullable String state) {
    this.state = state;
  }

  public @Nullable String getPostCode() {
    return postCode;
  }

  public void setPostCode(@Nullable String postCode) {
    this.postCode = postCode;
  }

  public @Nullable String getCity() {
    return city;
  }

  public void setCity(@Nullable String city) {
    this.city = city;
  }

  public @Nullable LocalDate getDob() {
    return dob;
  }

  public void setDob(@Nullable LocalDate dob) {
    this.dob = dob;
  }

  public @Nullable Instant getCreatedAt() {
    return createdAt;
  }

  public Map<String, Object> getMetaData() {
    return metaData;
  }

  public void setMetaData(Map<String, Object> metaData) {
    this.metaData = new LinkedHashMap<>(metaData);
  }
}
