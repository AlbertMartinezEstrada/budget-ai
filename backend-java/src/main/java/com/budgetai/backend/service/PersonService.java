package com.budgetai.backend.service;

import com.budgetai.backend.model.Person;
import com.budgetai.backend.repository.PersonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Les persones dels deutes.
 *
 * Es poden crear soles, des de Deutes, o al moment, en repartir una despesa
 * compartida: una persona que arriba només amb el nom es busca per nom (sense
 * distingir majúscules) i, si no hi és, es crea. Així «joan» i «Joan» són la
 * mateixa persona i no dos blocs a Deutes.
 */
@Service
public class PersonService {

    static final int MAX_NAME_LENGTH = 150;

    private final PersonRepository personRepository;

    public PersonService(PersonRepository personRepository) {
        this.personRepository = personRepository;
    }

    @Transactional(readOnly = true)
    public List<Person> list() {
        return personRepository.findAllByOrderByNameAsc();
    }

    @Transactional
    public Person create(Person request) {
        return findOrCreate(request == null ? null : request.getName());
    }

    /**
     * La persona d'una petició: per l'identificador si en porta, o pel nom.
     *
     * Sense @Transactional propi: la crida l'alta d'un deute o una despesa
     * compartida, que ja en porten una d'escriptura.
     *
     * @return null si no se'n diu cap
     */
    public Person resolve(Person reference) {
        if (reference == null) return null;
        if (reference.getId() != null) {
            return personRepository.findById(reference.getId())
                    .orElseThrow(() -> new InvalidInputException("people.gone"));
        }
        if (reference.getName() == null || reference.getName().isBlank()) return null;
        return findOrCreate(reference.getName());
    }

    private Person findOrCreate(String rawName) {
        String name = rawName == null ? "" : rawName.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) throw new InvalidInputException("people.name-missing");
        if (name.length() > MAX_NAME_LENGTH) {
            throw new InvalidInputException("people.name-too-long", "max", MAX_NAME_LENGTH);
        }
        return personRepository.findByNameIgnoreCase(name)
                .orElseGet(() -> personRepository.save(new Person(name)));
    }
}
