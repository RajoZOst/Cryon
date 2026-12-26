package com.rajozost.anticheat.core.shield;

/**
 * What one viewer's client holds of another player at the metadata entries {@link MetadataSpoof} replaces, so that a
 * value it holds already is not sent again. Owned by the viewer's network thread.
 */
public final class ShownPlayer {

    /** NaN and -1: not known, so whatever comes is sent. */
    private float health = Float.NaN;
    private float absorption = Float.NaN;
    private int potionColor = -1;
    private int potionAmbient = -1;

    ShownPlayer() {
    }

    /** The client set the health to 0 itself (entity status 3, a death): the next value is sent, whatever it is. */
    public void died() {
        health = Float.NaN;
    }

    /** Whether the client holds {@code value} at {@code index}; a value of another type is never held. */
    boolean holds(int index, Object value) {
        switch (index) {
            case MetadataSpoof.HEALTH:
                return value instanceof Float && (Float) value == health;
            case MetadataSpoof.ABSORPTION:
                return value instanceof Float && (Float) value == absorption;
            case MetadataSpoof.POTION_COLOR:
                return value instanceof Integer && (Integer) value == potionColor;
            case MetadataSpoof.POTION_AMBIENT:
                return value instanceof Byte && (Byte) value == potionAmbient;
            default:
                return false;
        }
    }

    /** {@code value} goes out at {@code index}. */
    void sent(int index, Object value) {
        switch (index) {
            case MetadataSpoof.HEALTH:
                health = value instanceof Float ? (Float) value : Float.NaN;
                break;
            case MetadataSpoof.ABSORPTION:
                absorption = value instanceof Float ? (Float) value : Float.NaN;
                break;
            case MetadataSpoof.POTION_COLOR:
                potionColor = value instanceof Integer ? (Integer) value : -1;
                break;
            case MetadataSpoof.POTION_AMBIENT:
                potionAmbient = value instanceof Byte ? (Byte) value : -1;
                break;
            default:
                break;
        }
    }
}
