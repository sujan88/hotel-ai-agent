package com.example.hotelai.tools;

/** How much a tool can change in the real world. Set per tool with {@link ToolRisk}. */
public enum ToolRiskLevel {
    /** Looks something up. Changes nothing. */
    READ,
    /** Changes data or prepares a change. Anything the user must still confirm belongs here. */
    WRITE,
    /** Moves money or commits to a charge. */
    PAYMENT
}
