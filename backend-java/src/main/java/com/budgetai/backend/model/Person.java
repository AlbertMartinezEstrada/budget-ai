package com.budgetai.backend.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Una persona amb qui hi ha deutes: la que em deu la seva part d'un sopar o a
 * qui dec un préstec. Els deutes d'una persona es veuen junts a Deutes.
 *
 * Només el nom: per saber qui deu què no cal res més.
 */
@Entity
@Table(name = "people")
@Data
@NoArgsConstructor
public class Person {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "nom", unique = true, nullable = false)
    @JsonProperty("nom")
    private String name;

    public Person(String name) {
        this.name = name;
    }
}
