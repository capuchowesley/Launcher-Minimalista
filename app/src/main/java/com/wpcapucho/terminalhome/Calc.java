package com.wpcapucho.terminalhome;

/**
 * Calculadora com parser próprio (descida recursiva).
 * Não usa eval nem execução de código: só aritmética.
 * Suporta + - * / % ^, parênteses, pi, e, sqrt, sin, cos, tan,
 * asin, acos, atan, log (base 10), ln, abs, floor, ceil, round.
 */
final class Calc {

    private final String s;
    private int pos;

    private Calc(String s) {
        this.s = s;
    }

    static double eval(String expr) {
        if (expr == null || expr.trim().isEmpty()) {
            throw new IllegalArgumentException("expressão vazia");
        }
        if (expr.length() > 200) {
            throw new IllegalArgumentException("expressão longa demais (máx. 200 caracteres)");
        }
        Calc c = new Calc(expr.replace(',', '.').replace('×', '*').replace('÷', '/'));
        double v = c.parseExpr();
        c.skipSpaces();
        if (c.pos < c.s.length()) {
            throw new IllegalArgumentException("não entendi a partir de: " + c.s.substring(c.pos));
        }
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            throw new IllegalArgumentException("resultado indefinido (divisão por zero?)");
        }
        return v;
    }

    static String format(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return String.valueOf((long) v);
        }
        String out = String.format(java.util.Locale.US, "%.10f", v);
        out = out.replaceAll("0+$", "").replaceAll("\\.$", "");
        return out;
    }

    private void skipSpaces() {
        while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
    }

    private boolean eat(char ch) {
        skipSpaces();
        if (pos < s.length() && s.charAt(pos) == ch) {
            pos++;
            return true;
        }
        return false;
    }

    private double parseExpr() {
        double v = parseTerm();
        while (true) {
            if (eat('+')) v += parseTerm();
            else if (eat('-')) v -= parseTerm();
            else return v;
        }
    }

    private double parseTerm() {
        double v = parsePower();
        while (true) {
            if (eat('*')) v *= parsePower();
            else if (eat('/')) v /= parsePower();
            else if (eat('%')) v %= parsePower();
            else return v;
        }
    }

    private double parsePower() {
        double base = parseUnary();
        if (eat('^')) {
            double exp = parsePower(); // associativo à direita
            return Math.pow(base, exp);
        }
        return base;
    }

    private double parseUnary() {
        if (eat('+')) return parseUnary();
        if (eat('-')) return -parseUnary();
        return parseAtom();
    }

    private double parseAtom() {
        skipSpaces();
        if (pos >= s.length()) throw new IllegalArgumentException("fim inesperado da expressão");
        char ch = s.charAt(pos);
        if (ch == '(') {
            pos++;
            double v = parseExpr();
            if (!eat(')')) throw new IllegalArgumentException("falta fechar parêntese");
            return v;
        }
        if (Character.isDigit(ch) || ch == '.') {
            int start = pos;
            boolean dot = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (Character.isDigit(c)) pos++;
                else if (c == '.' && !dot) {
                    dot = true;
                    pos++;
                } else break;
            }
            try {
                return Double.parseDouble(s.substring(start, pos));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("número inválido");
            }
        }
        if (Character.isLetter(ch)) {
            int start = pos;
            while (pos < s.length() && Character.isLetter(s.charAt(pos))) pos++;
            String name = s.substring(start, pos).toLowerCase(java.util.Locale.ROOT);
            switch (name) {
                case "pi":
                    return Math.PI;
                case "e":
                    return Math.E;
                default:
                    break;
            }
            if (!eat('(')) {
                throw new IllegalArgumentException("função desconhecida: " + name);
            }
            double arg = parseExpr();
            if (!eat(')')) throw new IllegalArgumentException("falta fechar parêntese em " + name);
            switch (name) {
                case "sqrt": return Math.sqrt(arg);
                case "sin": return Math.sin(Math.toRadians(arg));
                case "cos": return Math.cos(Math.toRadians(arg));
                case "tan": return Math.tan(Math.toRadians(arg));
                case "asin": return Math.toDegrees(Math.asin(arg));
                case "acos": return Math.toDegrees(Math.acos(arg));
                case "atan": return Math.toDegrees(Math.atan(arg));
                case "log": return Math.log10(arg);
                case "ln": return Math.log(arg);
                case "abs": return Math.abs(arg);
                case "floor": return Math.floor(arg);
                case "ceil": return Math.ceil(arg);
                case "round": return Math.round(arg);
                default:
                    throw new IllegalArgumentException("função desconhecida: " + name);
            }
        }
        throw new IllegalArgumentException("caractere inesperado: '" + ch + "'");
    }
}
