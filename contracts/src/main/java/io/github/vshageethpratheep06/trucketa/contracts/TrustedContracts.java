package io.github.vshageethpratheep06.trucketa.contracts;

import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.avro.util.ClassSecurityValidator;

/**
 * Since Avro 1.11.4 / 1.12.0 (CVE-2024-47561), Avro only loads classes named in a schema if they are trusted.
 * This trusts the generated classes in this package, and nothing else, so the protection stays on for any
 * other class name a schema might contain.
 *
 * <p>Call it wherever an Avro serializer or deserializer is set up. Safe to call more than once.
 */
public final class TrustedContracts {

    private static final String PACKAGE = TrustedContracts.class.getPackageName();
    private static final AtomicBoolean installed = new AtomicBoolean();

    private TrustedContracts() {
    }

    public static void install() {
        if (installed.compareAndSet(false, true)) {
            ClassSecurityValidator.ClassSecurityPredicate previous = ClassSecurityValidator.getGlobal();
            ClassSecurityValidator.setGlobal(ClassSecurityValidator.composite(
                    previous, clazz -> clazz.getPackageName().equals(PACKAGE)));
        }
    }
}
