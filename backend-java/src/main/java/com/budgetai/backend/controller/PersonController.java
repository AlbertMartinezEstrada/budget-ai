package com.budgetai.backend.controller;

import com.budgetai.backend.model.Person;
import com.budgetai.backend.service.PersonService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Les persones dels deutes, per triar-les als desplegables. */
@RestController
@RequestMapping("/persones")
public class PersonController {

    private final PersonService personService;

    public PersonController(PersonService personService) {
        this.personService = personService;
    }

    /** Per ordre alfabètic. */
    @GetMapping
    public List<Person> list() {
        return personService.list();
    }

    /** {"nom": "Joan"}. Si ja hi és (sense mirar majúscules), torna la que hi ha. */
    @PostMapping
    public Person create(@RequestBody Person request) {
        return personService.create(request);
    }
}
