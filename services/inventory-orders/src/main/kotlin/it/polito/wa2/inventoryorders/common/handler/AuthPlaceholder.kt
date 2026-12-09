package it.polito.wa2.inventoryorders.common.handler

// TODO(keycloak): delete this file when the user is read from the JWT (its sub)

/**
 * Header that tells the controllers who the user is, until Keycloak is integrated: the same as the catalogue.
 * A customer and an organizer are the same kind of user: the use case decides how the user is read.
 */
const val USER_HEADER = "X-User-Id"
