package com.vibecode.mouse;

interface IInputInjector {
    void injectTouch(int action, float x, float y);
    void destroy();
}
