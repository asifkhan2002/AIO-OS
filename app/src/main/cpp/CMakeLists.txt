cmake_minimum_required(VERSION 3.22.1)
project("aioos_native" C)

add_library(aioos_native SHARED fd_helper.c)
