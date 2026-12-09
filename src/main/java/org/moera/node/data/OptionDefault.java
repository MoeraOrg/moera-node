package org.moera.node.data;

import java.util.UUID;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.moera.node.option.Options;

@Entity
@Table(name = "option_defaults")
public class OptionDefault {

    @Id
    private UUID id;

    @NotNull
    @Size(max = 128)
    private String name;

    @Size(max = Options.MAX_VALUE_LENGTH)
    private String value;

    private Boolean privileged;

    public OptionDefault() {
    }

    public OptionDefault(String name) {
        this.name = name;
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public Boolean getPrivileged() {
        return privileged;
    }

    public void setPrivileged(Boolean privileged) {
        this.privileged = privileged;
    }

}
