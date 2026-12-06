package br.ufla.gat108.safety;

import br.ufla.gat108.domain.InvalidDomainException;

/** Contato de segurança que recebe o alerta. Telefone com 8 a 15 dígitos, opcionalmente iniciado por '+'. */
public record EmergencyContact(String name, String phone) {
    public EmergencyContact {
        if (name == null || name.isBlank()) {
            throw new InvalidDomainException("contact name must not be blank");
        }
        if (phone == null) {
            throw new InvalidDomainException("contact phone must not be null");
        }
        String normalized = phone.replaceAll("[\\s()\\-.]", "");
        if (!normalized.matches("\\+?\\d{8,15}")) {
            throw new InvalidDomainException("contact phone must have 8 to 15 digits");
        }
        name = name.trim();
        phone = normalized;
    }
}
