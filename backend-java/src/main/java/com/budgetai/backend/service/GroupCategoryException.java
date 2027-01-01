package com.budgetai.backend.service;

/** La categoria triada és un grup: un moviment només pot anar a una fulla. */
public class GroupCategoryException extends InvalidInputException {

    public GroupCategoryException(String categoryName) {
        super("common.category-is-group", "name", categoryName);
    }
}
